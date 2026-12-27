#!/usr/bin/env python3
"""2.3 Ph52: PC-X, a real Ferry on the CI host whose files DeleteOriginalsTest can change **while the phone checks them** (rule 0,
clause 7). Usage: delete_pc.py <folder of ferry.py> <ferry.py's own arguments>. Needs FERRY_CI=1; never in the zip.

The test talks to it through `GET /api/v1/fs/hash?ci=<order>`, so that everything else is the real program:
  slow:<seconds>   every `fresh=1` answer comes so much later (0 = at once)
  change:<name>    the file in the inbox gets another byte at its end, as an edit on the PC would do
  remove:<name>    the file is gone
  noloc:<0|1>      answers to uploads don't say where the file lies, as a 2.2 PC's
  hashes           {"fresh": n, "remembered": n}: how often files were asked for since the last `hashes`
  off              the PC goes off (the process ends)
"""
import os
import sys
import time


def install(ferry, fsapi, inbox):
    state = {"slow": 0.0, "noloc": False, "fresh": 0, "remembered": 0}
    real_hash = fsapi.hash_

    def path(name):
        assert name and name == os.path.basename(name), name
        return os.path.join(inbox, name)

    def order(text):
        what, _, arg = text.partition(":")
        if what == "slow":
            state["slow"] = float(arg)
        elif what == "change":
            with open(path(arg), "ab") as f:
                f.write(b"x")
        elif what == "remove":
            os.remove(path(arg))
        elif what == "noloc":
            state["noloc"] = arg == "1"
        elif what == "hashes":
            out = {k: state[k] for k in ("fresh", "remembered")}
            state.update(fresh=0, remembered=0)
            return out
        elif what == "off":
            os._exit(0)
        else:
            raise ValueError(text)
        return {"ok": True}

    def hash_(handler):
        ci = handler.q.get("ci")
        if ci:
            return handler.send_json(200, order(ci))
        fresh = handler.q.get("fresh") == "1"
        state["fresh" if fresh else "remembered"] += 1
        if fresh and state["slow"]:
            time.sleep(state["slow"])
        return real_hash(handler)

    fsapi.hash_ = hash_
    handlers = [c for c in vars(ferry).values() if isinstance(c, type) and "_loc" in vars(c)]
    assert len(handlers) == 1, handlers
    real_loc = handlers[0]._loc
    handlers[0]._loc = lambda self, *a: {} if state["noloc"] else real_loc(self, *a)


def main():
    if os.environ.get("FERRY_CI") != "1":
        return "for Ferry's own checks only"
    folder, args = os.path.abspath(sys.argv[1]), sys.argv[2:]
    sys.path[0] = folder
    import ferry
    import fsapi
    install(ferry, fsapi, os.path.abspath(args[args.index("--inbox") + 1]))
    return ferry.main(args)


if __name__ == "__main__":
    sys.exit(main())
