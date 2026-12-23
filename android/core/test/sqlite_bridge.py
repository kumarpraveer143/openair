"""Real SQLite for the tests. One JSON request a line. Query arguments are bound as text, as Android does."""
import json, sqlite3, sys
db = sqlite3.connect(":memory:", isolation_level=None)
db.row_factory = sqlite3.Row
db.execute("PRAGMA foreign_keys = ON")
for line in sys.stdin:
    q = json.loads(line)
    try:
        args = q.get("args") or []
        if q["do"] == "query":
            c = db.execute(q["sql"], [str(a) for a in args])
            out = {"rows": [dict(r) for r in c.fetchall()]}
        else:
            c = db.execute(q["sql"], args)
            out = {"id": c.lastrowid}
    except Exception as e:
        out = {"error": str(e)}
    print(json.dumps(out), flush=True)
