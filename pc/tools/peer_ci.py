"""2.3 Ph39 (plan 4.3): the PC's own client (peer.py) against the device at HOST:PORT, for the emulator jobs.

    python peer_ci.py browse HOST:PORT [--wait S] [--min N]     every place, every folder; each file fetched and compared
    python peer_ci.py send N HOST:PORT [--wait S]               N made-up files in one batch
Exit 0 and a last line "peer_ci … ok", or 1 and the reason. Sends and compares only; it changes nothing on the device.
"""
import argparse
import hashlib
import io
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import homenet  # noqa: E402
import peer  # noqa: E402

OWN = {"id": "c1c1c1c1c1c1c1c1", "name": "CI host"}
MAX_FILES = 200


def find(address, wait):
    """The device there, by the way the program finds one; its address is given, broadcasts don't reach an emulator."""
    host, _, port = address.rpartition(":")
    peers = peer.Peers(lambda: OWN, homenet.HomeNets(adapters=[]), [(host, int(port))])
    end = time.monotonic() + wait
    while True:
        found = peers.refresh()
        if found:
            return peers, found[0]
        if time.monotonic() > end:
            raise SystemExit("peer_ci: nobody with an id answers at %s" % address)
        time.sleep(1)


def browse(client, least):
    files = folders = size = 0
    todo = [({"root": r["id"], "parts": []}) for r in client.get_json("fs/roots", None)["roots"]]
    while todo and files < MAX_FILES:
        loc = todo.pop(0)
        folders += 1
        for e in client.get_json("fs/list", loc)["entries"]:
            at = {"root": loc["root"], "parts": loc["parts"] + [e.get("key") or e["name"]]}
            if e["kind"] == "folder":
                todo.append(at)
                continue
            with client.open("fs/file", at) as r:
                data = r.read()
            h = client.file_hash(at, len(data))
            if (hashlib.sha256(data).hexdigest(), len(data)) != (h["sha256"], h["size"]) or len(data) != e["size"]:
                raise SystemExit("peer_ci: a file arrived with other bytes (%d)" % len(data))
            files, size = files + 1, size + len(data)
    if files < least:
        raise SystemExit("peer_ci: %d files, wanted %d" % (files, least))
    return "folders=%d files=%d bytes=%d" % (folders, files, size)


def send(client, n):
    results = []
    for i in range(1, n + 1):
        data = hashlib.sha256(b"peer_ci %d" % i).digest() * (1000 * i)
        res = client.send(io.BytesIO(data), len(data), "from-pc-%02d.bin" % i, 1700000000000 + i * 1000, "c1c1;%d;%d" % (i, n))
        results.append(res["result"])
    return "files=%d results=%s" % (n, ",".join(results))


def main(argv=None):
    p = argparse.ArgumentParser()
    p.add_argument("what", choices=["browse", "send"])
    p.add_argument("args", nargs="+")
    p.add_argument("--wait", type=float, default=0)
    p.add_argument("--min", type=int, default=1)
    a = p.parse_args(argv)
    if len(a.args) != (2 if a.what == "send" else 1):
        p.error("wrong arguments")
    try:
        peers, there = find(a.args[-1], a.wait)
        c = peers.client(there)
        text = send(c, int(a.args[0])) if a.what == "send" else browse(c, a.min)
    except peer.PeerError as e:
        raise SystemExit("peer_ci: %s failed: %s" % (a.what, e))
    print("peer_ci %s type=%s %s ok" % (a.what, there.type, text), flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
