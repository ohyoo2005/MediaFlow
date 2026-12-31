"""Builds the application package of the current system: python ci/package.py mediaflow.jar VERSION OUTPUT_DIR

The package carries its own Java runtime and FFmpeg, so the user installs nothing.
"""
import gzip, hashlib, pathlib, platform, shutil, subprocess, sys, tarfile, tempfile, urllib.request, zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
# BtbN rebuilds its "latest" release, so the checksum comes from the same release
BTBN = "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/"
STATIC = "https://github.com/eugeneware/ffmpeg-static/releases/download/b6.1.1/"
# pinned: these files never change
MAC = {
    "arm64": {"ffmpeg-darwin-arm64.gz": "8923876afa8db5585022d7860ec7e589af192f441c56793971276d450ed3bbfa",
              "ffprobe-darwin-arm64.gz": "d986a8ec7b030899fe66a8a288ed809a3543338705a3ce178cfb85869c5d80be",
              "darwin-arm64.LICENSE": "cb48bf09a11f5fb576cddb0431c8f5ed0a60157a9ec942adffc13907cbe083f2"},
    "x64": {"ffmpeg-darwin-x64.gz": "929b375c1182d956c51f7ac25e0b2b0411fb01f6f407aa15c9758efeb4242106",
            "ffprobe-darwin-x64.gz": "d4da574d6e2e197bd259b47d69cf262df9e312af24ad960444f6d806d3d4c186",
            "darwin-arm64.LICENSE": "cb48bf09a11f5fb576cddb0431c8f5ed0a60157a9ec942adffc13907cbe083f2"},
}


def download(url, target, sha256):
    for attempt in range(1, 4):
        try:
            urllib.request.urlretrieve(url, target)
            break
        except OSError:
            if attempt == 3:
                raise
    found = hashlib.sha256(target.read_bytes()).hexdigest()
    if found != sha256:
        sys.exit(f"checksum mismatch for {url}: expected {sha256}, got {found}")
    return target


def bundle_ffmpeg(system, arm, into, work):
    into.mkdir(parents=True)
    if system == "Darwin":
        for name, sha256 in MAC["arm64" if arm else "x64"].items():
            file = download(STATIC + name, work / name, sha256)
            if name.endswith(".gz"):
                tool = into / name.split("-")[0]
                tool.write_bytes(gzip.decompress(file.read_bytes()))
                tool.chmod(0o755)
            else:
                shutil.copy(file, into / "LICENSE.txt")
        return
    name = (f"ffmpeg-n8.1-latest-win{'arm64' if arm else '64'}-gpl-8.1.zip" if system == "Windows"
            else f"ffmpeg-n8.1-latest-linux{'arm64' if arm else '64'}-gpl-8.1.tar.xz")
    with urllib.request.urlopen(BTBN + "checksums.sha256", timeout=60) as response:
        sums = dict(line.split()[::-1] for line in response.read().decode().splitlines() if line.strip())
    archive = download(BTBN + name, work / name, sums[name])
    wanted = {"ffmpeg", "ffmpeg.exe", "ffprobe", "ffprobe.exe", "LICENSE.txt"}
    if name.endswith(".zip"):
        with zipfile.ZipFile(archive) as packed:
            for entry in packed.namelist():
                if entry.rsplit("/", 1)[-1] in wanted:
                    (into / entry.rsplit("/", 1)[-1]).write_bytes(packed.read(entry))
    else:
        with tarfile.open(archive) as packed:
            for entry in packed.getmembers():
                leaf = entry.name.rsplit("/", 1)[-1]
                if entry.isfile() and leaf in wanted:
                    target = into / leaf
                    target.write_bytes(packed.extractfile(entry).read())
                    target.chmod(0o755)
    missing = [t for t in ("ffmpeg", "ffprobe") if not (into / t).exists() and not (into / f"{t}.exe").exists()]
    if missing:
        sys.exit(f"{name} did not contain {missing}")


def main(jar, version, out):
    system = platform.system()
    arm = platform.machine().lower() in ("arm64", "aarch64")
    out = pathlib.Path(out).resolve()
    out.mkdir(parents=True, exist_ok=True)
    numeric = version.split("-")[0]
    if system == "Darwin" and numeric.startswith("0."):
        numeric = "1.0.0"  # macOS refuses a leading zero; the real version is in the file name
    with tempfile.TemporaryDirectory() as temp:
        work = pathlib.Path(temp)
        app = work / "input"
        app.mkdir()
        shutil.copy(jar, app / "mediaflow.jar")
        shutil.copy(ROOT / "deploy" / "THIRD-PARTY.txt", app / "THIRD-PARTY.txt")
        bundle_ffmpeg(system, arm, app / "ffmpeg", work)
        icon = {"Windows": "mediaflow.ico", "Darwin": "mediaflow.icns"}.get(system, "mediaflow.png")
        jpackage = shutil.which("jpackage") or sys.exit("jpackage (JDK 25) is not on the PATH")
        command = [jpackage, "--type", "app-image", "--name", "MediaFlow", "--app-version", numeric,
                   "--input", str(app), "--main-jar", "mediaflow.jar", "--dest", str(work / "image"),
                   "--icon", str(ROOT / "deploy" / "icons" / icon)]
        for option in ("-Dmediaflow.desktop=true", "-XX:MaxRAMPercentage=50", "-XX:+ExitOnOutOfMemoryError",
                       "--enable-native-access=ALL-UNNAMED"):
            command += ["--java-options", option]
        subprocess.run(command, check=True)
        label = {"Windows": "windows", "Darwin": "macos", "Linux": "linux"}[system]
        base = out / f"mediaflow-{version}-{label}-{'arm64' if arm else 'x64'}"
        if system == "Darwin":
            package = base.with_name(base.name + ".zip")
            subprocess.run(["ditto", "-c", "-k", "--keepParent", str(work / "image" / "MediaFlow.app"), str(package)],
                           check=True)
        else:
            package = pathlib.Path(shutil.make_archive(str(base), "zip" if system == "Windows" else "gztar",
                                                       work / "image", "MediaFlow"))
    digest = hashlib.sha256(package.read_bytes()).hexdigest()
    package.with_name(package.name + ".sha256").write_text(f"{digest}  {package.name}\n")
    print(package)


if __name__ == "__main__":
    main(*sys.argv[1:4])
