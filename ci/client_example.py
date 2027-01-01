"""The smallest complete client: python3 client_example.py http://host:8080 <6-digit code>

Pairs, then reads what a player needs. CI runs it against the real jar, so docs/INTEGRATION.md stays true.
Keep the token in the platform's secure storage; never log it or the addresses that contain it.
"""
import json, sys, time, urllib.error, urllib.request


def send(url, data, headers):
    try:
        call = urllib.request.Request(url, data=data, headers=headers)
        with urllib.request.urlopen(call, timeout=10) as response:
            return response.status, response.headers, response.read().decode()
    except urllib.error.HTTPError as error:
        return error.code, error.headers, ""


def request(url, data=None, headers=None):
    """Honours Retry-After once; every other failure is the caller's to handle."""
    status, answered, body = send(url, data, headers or {})
    if status == 429:
        time.sleep(int(answered.get("Retry-After", "60")))
        status, answered, body = send(url, data, headers or {})
    return status, answered, body


def pair(server, code):
    status, _, body = request(server + "/api/v1/pair", json.dumps({"code": code}).encode(),
                              {"Content-Type": "application/json"})
    if status != 200:
        raise SystemExit(f"pairing failed ({status}): ask for a new code")
    return json.loads(body)["token"]


def playlist(root, etag=None):
    """Returns (list, etag); list is None when the one already held is still current."""
    status, headers, body = request(root + "/playlist.m3u", headers={"If-None-Match": etag} if etag else {})
    if status == 304:
        return None, etag
    if status != 200:
        raise SystemExit(f"playlist unavailable ({status}): keep the last one" if status != 401
                         else "the link was revoked or has expired: pair again")
    return body, headers.get("ETag")


def main(server, code):
    server = server.rstrip("/")
    # the address the user reached is the one to keep using; the server's other addresses may not be reachable
    root = f"{server}/sub/{pair(server, code)}"
    channels, etag = playlist(root)
    assert playlist(root, etag)[0] is None, "an unchanged list is not sent twice"
    _, _, body = request(root + "/device.json")
    sync = json.loads(body)
    print(f"paired as {sync['name']}: {channels.count('#EXTINF')} channels, "
          f"valid until {sync['expires']}, check again in {sync['refreshSeconds']} s")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
