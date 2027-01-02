"""End-to-end check of `java -jar`: python ci/smoke_jar.py path/to/mediaflow.jar [--ui] [--acme]

python ci/smoke_jar.py path/to/MediaFlow --app checks an application package instead, with nothing on the PATH.
"""
import http.server, importlib, json, os, pathlib, shutil, signal, ssl, subprocess, sys, tempfile, threading, time, urllib.error, urllib.request

jar = str(pathlib.Path(sys.argv[1]).resolve())
APP = "http://127.0.0.1:18080"
TOKEN = "smoke-admin-token-0001"
CHOSEN = "browser-password-1"  # what ci/ui_test.py sets as well


class Origin(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        port = self.server.server_address[1]
        body = {"/a.ts": bytes(200_000),
                "/list": f"Door Camera HD,http://127.0.0.1:{port}/a.ts\n".encode(),
                "/list2": f"Kitchen,http://localhost:{port}/a.ts\n".encode()}.get(self.path)
        self.send_response(200 if body else 404)
        self.send_header("Content-Length", str(len(body or b"")))
        self.end_headers()
        self.wfile.write(body or b"")

    def log_message(self, *args):
        pass


CURRENT = object()  # whatever TOKEN is now: the desktop run uses the one the application made


def call(path, method="GET", token=CURRENT, body=None):
    token = TOKEN if token is CURRENT else token
    request = urllib.request.Request(APP + path, method=method,
                                     data=None if body is None else json.dumps(body).encode())
    if token:
        request.add_header("Authorization", "Bearer " + token)
    if body is not None:
        request.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(request, timeout=5) as response:
        return response.read().decode()


def status_of(*args, **kwargs):
    try:
        call(*args, **kwargs)
        return 200
    except urllib.error.HTTPError as error:
        return error.code


def change(**lists):
    """Replaces the given lists of the managed configuration."""
    current = json.loads(call("/api/v1/config"))
    body = {key: lists.get(key, current[key]) for key in ("revision", "grants", "sources", "channels")}
    return json.loads(call("/api/v1/config", "PUT", body=body))


def wait_for(check, log, what):
    deadline = time.time() + 90
    while time.time() < deadline:
        try:
            if check():
                return
        except OSError:
            pass  # not listening yet: try again until the deadline
        time.sleep(1)
    sys.exit(f"timed out: {what}\n{log.read_text(errors='replace')}")


def new_certificate(work, common_name):
    """Writes a fresh self-signed pair over tls.crt and tls.key, as a renewal would. Returns the DER bytes."""
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "90",
                    "-subj", f"/CN={common_name}", "-keyout", str(work / "tls.key"),
                    "-out", str(work / "tls.crt")], check=True, capture_output=True)
    return ssl.PEM_cert_to_DER_cert((work / "tls.crt").read_text())


def served_certificate(port):
    return ssl.PEM_cert_to_DER_cert(ssl.get_server_certificate(("127.0.0.1", port), timeout=5))


def start(work, name, *args, env=None):
    log = work / name
    with log.open("wb") as out:
        process = subprocess.Popen(["java", "-jar", jar, *args], cwd=work, stdout=out, stderr=subprocess.STDOUT,
                                   env={**os.environ, **(env or {})})
    return process, log


def desktop_first_run():
    """What a double click does: own data directory, generated token, set-up, start at sign-in."""
    global APP, TOKEN
    home = pathlib.Path(tempfile.mkdtemp(dir=work))
    data = {"win32": home / "MediaFlow", "darwin": home / "Library/Application Support/MediaFlow"}.get(
        sys.platform, home / "mediaflow") / "data"
    env = {**os.environ, "XDG_DATA_HOME": str(home), "LOCALAPPDATA": str(home), "APPDATA": str(home / "roaming")}
    if "--app" in sys.argv:
        # the package must bring its own Java and FFmpeg
        nothing = home / "empty-path"
        nothing.mkdir()
        env.pop("JAVA_HOME", None)
        env["PATH"] = str(nothing)
        env["JAVA_TOOL_OPTIONS"] = f"-Djava.awt.headless=true -Duser.home={home}"
        command = [jar, "--server.port=18083"]
    else:
        command = ["java", "-Dmediaflow.desktop=true", "-Djava.awt.headless=true", f"-Duser.home={home}",
                   "-jar", jar, "--server.port=18083"]
    before = APP, TOKEN
    APP = "http://127.0.0.1:18083"

    def launch(name):
        log = work / name
        with log.open("wb") as out:
            process = subprocess.Popen(command, cwd=home, env=env, stdout=out, stderr=subprocess.STDOUT,
                                       start_new_session=True)
        running.append(process)
        wait_for(lambda: '"UP"' in call("/actuator/health", token=None), log, "desktop start")
        return process, log

    app, log = launch("desktop.log")
    TOKEN = (data / "admin-token").read_text().strip()
    system = json.loads(call("/api/v1/system"))
    assert system["needsSetup"] is True and system["autostart"] is False, system
    # the initial password can do nothing but be replaced
    assert system["passwordInitial"] is True and status_of("/api/v1/config") == 428, system
    listing = f"http://127.0.0.1:{origin.server_address[1]}/list"
    if "--ui" in sys.argv:
        importlib.import_module("ui_test").first_run(APP, TOKEN, listing)
        TOKEN = CHOSEN
    else:
        call("/api/v1/system/password", "POST", body={"current": TOKEN, "password": CHOSEN})
        TOKEN = CHOSEN
        found = json.loads(call("/api/v1/import/preview", "POST", body={"url": listing, "lan": True}))
        change(grants=[{"id": "setup-1", "host": "127.0.0.1", "basis": "smoke test", "lan": True}],
               sources=[{"id": "list-1", "location": found["location"]}],
               channels=[{"group": c["group"], "name": c["name"], "aliases": []} for c in found["preview"]["channels"]])
        call("/api/v1/system/autostart", "PUT", body={"enabled": True})
        call("/api/v1/refresh", "POST")
    if "--app" in sys.argv:
        assert json.loads(call("/api/v1/status"))["mediaInspection"] is True, "the bundled FFmpeg is not used"
    wait_for(lambda: "/a.ts" in call("/playlist.m3u"), log, "stream after set-up")
    assert json.loads(call("/api/v1/system"))["autostart"] is True
    stop(app)

    # everything survives a restart, and the set-up is not asked for again; as after an upgrade, which
    # keeps a copy of the data first
    marker = data / "installed-build"
    assert not marker.read_text().startswith("unpackaged"), "the jar does not know its own build"
    assert not (data / "upgrade-backups").exists()
    marker.write_text("an older build\n")
    app, log = launch("desktop-again.log")
    assert list((data / "upgrade-backups").glob("*/managed.tsv")), "no copy was kept before upgrading"
    assert not (data / "admin-token").exists(), "the initial password survived being replaced"
    assert json.loads(call("/api/v1/system"))["needsSetup"] is False
    wait_for(lambda: "/a.ts" in call("/playlist.m3u"), log, "stream after a restart")
    assert json.loads(call("/api/v1/system/autostart", "PUT", body={"enabled": False})) == {"enabled": False}
    stop(app)
    APP, TOKEN = before


def stop(process):
    if "--app" not in sys.argv:
        process.terminate()
    elif sys.platform == "win32":  # a package launcher starts the runtime as a child: stop the whole tree
        subprocess.run(["taskkill", "/T", "/F", "/PID", str(process.pid)], check=False, capture_output=True)
    else:
        os.killpg(process.pid, signal.SIGTERM)
    process.wait(30)
    if "--app" in sys.argv:
        deadline = time.time() + 30
        while time.time() < deadline:
            try:
                call("/actuator/health", token=None)
                time.sleep(1)
            except OSError:
                return
        sys.exit("the application did not stop")


origin = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Origin)
threading.Thread(target=origin.serve_forever, daemon=True).start()
work = pathlib.Path(tempfile.mkdtemp())
running = []
try:
    desktop_first_run()
    if "--app" in sys.argv:
        print("application package smoke test passed")
        sys.exit(0)

    # J2: nothing but the jar
    app, log = start(work, "empty.log", "--server.port=18080")
    running.append(app)
    wait_for(lambda: '"UP"' in call("/actuator/health"), log, "health")
    wait_for(lambda: json.loads(call("/api/v1/runs")), log, "startup run")
    assert call("/playlist.m3u").strip() == "#EXTM3U"
    assert json.loads(call("/api/v1/status"))["historyAvailable"] is True
    # A1: without a configured token the settings cannot be read or changed
    assert status_of("/api/v1/config", token=None) == 403
    assert "<title>MediaFlow" in call("/admin/index.html", token=None)
    stop(app)

    # J3: configuration from the working directory, template and alias files, real refresh
    port = origin.server_address[1]
    (work / "config").mkdir()
    (work / "config" / "template.txt").write_text("Home,#genre#\nDoor\n", encoding="utf-8")
    (work / "config" / "alias.txt").write_text("Door,re:(?i)^door.*\n", encoding="utf-8")
    (work / "config" / "mediaflow.yml").write_text(f"""mediaflow:
  admin-token: {TOKEN}
  template-file: config/template.txt
  alias-file: config/alias.txt
  grants:
    - id: local
      host: 127.0.0.1
      basis: smoke test
      lan: true
  sources:
    - id: smoke
      location: http://127.0.0.1:{port}/list
""", encoding="utf-8")
    app, log = start(work, "configured.log", "--server.port=18080")
    running.append(app)
    wait_for(lambda: "/a.ts" in call("/playlist.m3u"), log, "published stream")
    call("/api/v1/refresh", "POST")  # overwrite existing data files
    wait_for(lambda: not json.loads(call("/api/v1/status"))["running"], log, "second refresh")
    assert [r["status"] for r in json.loads(call("/api/v1/runs?limit=1"))] == ["SUCCESS"], call("/api/v1/runs")
    assert "restricted method" not in log.read_text(errors="replace"), log.read_text(errors="replace")

    # settings added through the API take effect without a restart, and survive one
    change(grants=[{"id": "kitchen", "host": "localhost", "basis": "smoke test", "lan": True}],
           sources=[{"id": "kitchen", "location": f"http://localhost:{port}/list2"}],
           channels=[{"group": "Home", "name": "Kitchen"}])
    assert status_of("/api/v1/config", "PUT", body={"revision": 0, "grants": [], "sources": [],
                                                    "channels": []}) == 409
    call("/api/v1/refresh", "POST")
    wait_for(lambda: "//localhost:" in call("/playlist.m3u"), log, "stream added through the API")
    stop(app)
    app, log = start(work, "restarted.log", "--server.port=18080")
    running.append(app)
    wait_for(lambda: "//localhost:" in call("/playlist.m3u"), log, "managed stream after restart")
    if "--ui" in sys.argv:
        import ui_test
        ui_test.run(APP, TOKEN)
    # M12: a client that only has a pairing code gets a link and plays through it
    code = json.loads(call("/api/v1/devices/pairing", "POST",
                           body={"name": "example", "scope": "PLAY", "validity": "DAY"}))["code"]
    said = subprocess.run([sys.executable, str(pathlib.Path(__file__).with_name("client_example.py")), APP, code],
                          capture_output=True, text=True, timeout=60)
    assert said.returncode == 0 and "paired as example" in said.stdout, said.stdout + said.stderr
    change(grants=[])  # A6: revocation is immediate
    assert "//localhost:" not in call("/playlist.m3u"), call("/playlist.m3u")
    assert "+kitchen" in call("/api/v1/audit") and "-kitchen" in call("/api/v1/audit")

    # S4: the tls profile serves HTTPS, and a renewed certificate is picked up without a restart
    tls = pathlib.Path(tempfile.mkdtemp(dir=work))
    first = new_certificate(tls, "before")
    secure, secure_log = start(tls, "tls.log", "--spring.profiles.active=tls", "--server.port=18443",
                               env={"MEDIAFLOW_TLS_CERTIFICATE": str(tls / "tls.crt"),
                                    "MEDIAFLOW_TLS_KEY": str(tls / "tls.key")})
    running.append(secure)
    wait_for(lambda: served_certificate(18443) == first, secure_log, "HTTPS")
    insecure = ssl._create_unverified_context()
    with urllib.request.urlopen("https://127.0.0.1:18443/actuator/health", context=insecure, timeout=5) as response:
        assert response.headers["Strict-Transport-Security"], response.headers
    renewed = new_certificate(tls, "after")
    wait_for(lambda: served_certificate(18443) == renewed, secure_log, "renewed certificate")
    assert secure.poll() is None
    stop(secure)

    # C1: with a real ACME server (Pebble) the jar orders its certificate and serves it, no restart
    if "--acme" in sys.argv:
        issued = pathlib.Path(tempfile.mkdtemp(dir=work))
        options = ("--server.port=18082", f"--mediaflow.admin-token={TOKEN}",
                   "--mediaflow.acme-directory=acme://pebble", "--mediaflow.challenge-port=5002",
                   "--mediaflow.https-port=18444")
        acme, acme_log = start(issued, "acme.log", *options)
        running.append(acme)
        APP = "http://127.0.0.1:18082"
        wait_for(lambda: '"UP"' in call("/actuator/health"), acme_log, "health")
        call("/api/v1/settings", "PUT", body={
            "refreshHours": 6, "fetchProxy": "", "https": True, "domain": "mediaflow.example.org",
            "email": "owner@example.org", "challenge": "http-01", "dnsProvider": "", "dnsKeyId": "",
            "dnsSecret": "", "acceptTerms": True})
        wait_for(lambda: json.loads(call("/api/v1/settings"))["status"]["active"], acme_log, "certificate")
        first = served_certificate(18444)
        assert json.loads(call("/api/v1/status"))["tls"]["state"] == "OK", call("/api/v1/status")
        stop(acme)
        acme, acme_log = start(issued, "acme-again.log", *options)
        running.append(acme)
        wait_for(lambda: served_certificate(18444) == first, acme_log, "stored certificate after a restart")
        stop(acme)
        APP = "http://127.0.0.1:18080"

    # J1: a second instance must not share the data directory
    second, second_log = start(work, "second.log", "--server.port=18081")
    running.append(second)
    assert second.wait(90) != 0
    assert "already in use" in second_log.read_text(errors="replace"), second_log.read_text(errors="replace")
    # A8: guessing is throttled (last, because it locks this address out for a minute)
    # earlier wrong attempts (the browser test makes one) count towards the same limit
    answers = [status_of("/api/v1/status", token="wrong-token-000000") for _ in range(11)]
    assert answers[-1] == 429 and set(answers) == {401, 429} and answers.index(429) <= 10, answers
    assert answers == sorted(answers), answers
    assert status_of("/api/v1/status") == 429, "a blocked address stays blocked"
    print("jar smoke test passed")
finally:
    for process in running:
        if process.poll() is None:
            stop(process)
    origin.shutdown()
    shutil.rmtree(work, ignore_errors=True)
