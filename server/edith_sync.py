"""EDiTH sync server: keeps the latest measurement plan for each access code.

A single Flask file, meant for PythonAnywhere. See README.md for the setup.

    python edith_sync.py add-code lab      create an access code for the group "lab"
    python edith_sync.py codes             list groups and their access codes
    python edith_sync.py history lab       list the stored versions of a plan
    python edith_sync.py restore lab 12    make version 12 the latest plan again
"""
import argparse
import hmac
import os
import re
import secrets
import sqlite3
import time
from contextlib import contextmanager
from pathlib import Path

from flask import Flask, jsonify, request

DATA_DIR = Path(os.environ.get("EDITH_SYNC_DATA") or Path(__file__).resolve().parent / "edith_sync_data")
KEEP_VERSIONS = 20
MAX_PLAN_BYTES = 1_000_000  # The app refuses larger plans, too.
MAX_DEVICE_LENGTH = 60
CODE_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"  # Without 0/o and 1/i/l, which are easily mixed up.

app = Flask(__name__)
app.config["DATA_DIR"] = DATA_DIR
app.config["MAX_CONTENT_LENGTH"] = MAX_PLAN_BYTES + 200_000  # Room for JSON escapes and metadata.


@contextmanager
def database():
    """One transaction that also locks out other writers, so two uploads cannot get the same version."""
    directory = Path(app.config["DATA_DIR"])
    directory.mkdir(parents=True, exist_ok=True)
    connection = sqlite3.connect(directory / "plans.sqlite3", timeout=15, isolation_level=None)
    connection.row_factory = sqlite3.Row
    try:
        connection.execute("BEGIN IMMEDIATE")
        connection.execute("CREATE TABLE IF NOT EXISTS codes (name TEXT PRIMARY KEY, code TEXT NOT NULL UNIQUE)")
        connection.execute(
            "CREATE TABLE IF NOT EXISTS plans (name TEXT, version INTEGER, uploaded_at INTEGER, "
            "device TEXT, plan TEXT, PRIMARY KEY (name, version))")
        yield connection
        connection.execute("COMMIT")
    except BaseException:
        if connection.in_transaction:
            connection.execute("ROLLBACK")
        raise
    finally:
        connection.close()


def normalize_code(code):
    """Case, spaces and dashes do not matter when somebody types a code."""
    return re.sub(r"[^a-z0-9]", "", code.lower())


def group_for_code(db, code):
    given = normalize_code(code).encode()
    group = None
    for row in db.execute("SELECT name, code FROM codes"):
        if hmac.compare_digest(normalize_code(row["code"]).encode(), given):
            group = row["name"]
    return group


def latest(db, group):
    return db.execute("SELECT * FROM plans WHERE name = ? ORDER BY version DESC LIMIT 1", (group,)).fetchone()


def store(db, group, device, plan):
    current = latest(db, group)
    version = current["version"] + 1 if current else 1
    db.execute("INSERT INTO plans VALUES (?, ?, ?, ?, ?)",
               (group, version, int(time.time() * 1000), device, plan))
    db.execute("DELETE FROM plans WHERE name = ? AND version <= ?", (group, version - KEEP_VERSIONS))
    return latest(db, group)


def describe(row, with_plan=False):
    fields = ["version", "uploaded_at", "device"] + (["plan"] if with_plan else [])
    return {field: row[field] for field in fields}


def error(status, code):
    return jsonify(error=code), status


@app.after_request
def never_cache(response):
    response.headers["Cache-Control"] = "no-store"
    return response


@app.get("/")
def index():
    return "EDiTH sync server is running.\n", 200, {"Content-Type": "text/plain; charset=utf-8"}


@app.get("/v1/plan")
def download():
    with database() as db:
        group = group_for_code(db, request.headers.get("X-EDiTH-Code", ""))
        if group is None:
            return error(401, "unknown_code")
        current = latest(db, group)
        return jsonify(describe(current, with_plan=True)) if current else error(404, "no_plan")


@app.put("/v1/plan")
def upload():
    """Stores {"plan", "device", "base_version"}.

    base_version is the version the device last uploaded or downloaded. If somebody else has uploaded
    since, the answer is 409 with that upload's details, and nothing is stored.
    """
    with database() as db:
        group = group_for_code(db, request.headers.get("X-EDiTH-Code", ""))
        if group is None:
            return error(401, "unknown_code")

        body = request.get_json(silent=True)
        if not isinstance(body, dict):
            return error(400, "invalid_request")
        plan, device, base_version = body.get("plan"), body.get("device"), body.get("base_version")
        if (not isinstance(plan, str) or not re.match(r"EDITH_PLAN_V\d+\r?\n", plan)
                or not isinstance(device, str) or type(base_version) is not int):
            return error(400, "invalid_request")
        try:
            size = len(plan.encode("utf-8"))
        except UnicodeEncodeError:  # A lone surrogate, which SQLite cannot store either.
            return error(400, "invalid_request")
        if size > MAX_PLAN_BYTES:
            return error(413, "too_large")
        device = "".join(c for c in device if c.isprintable()).strip()[:MAX_DEVICE_LENGTH] or "Unknown device"

        current = latest(db, group)
        if current and current["plan"] == plan:
            return jsonify(describe(current))  # A repeated upload, e.g. after a lost answer.
        if current and current["version"] != base_version:
            return jsonify(error="conflict", **describe(current)), 409
        return jsonify(describe(store(db, group, device, plan)))


def main(arguments=None):
    parser = argparse.ArgumentParser(description="Manage the EDiTH sync server")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("add-code", help="create an access code").add_argument("name")
    commands.add_parser("remove-code", help="revoke an access code, keeping its plans").add_argument("name")
    commands.add_parser("codes", help="list access codes")
    commands.add_parser("history", help="list stored versions").add_argument("name")
    restore = commands.add_parser("restore", help="make an old version the latest one")
    restore.add_argument("name")
    restore.add_argument("version", type=int)
    options = parser.parse_args(arguments)

    with database() as db:
        if options.command == "add-code":
            if db.execute("SELECT 1 FROM codes WHERE name = ?", (options.name,)).fetchone():
                parser.error(f"{options.name} already has a code. Run remove-code first to replace it.")
            code = "-".join("".join(secrets.choice(CODE_ALPHABET) for _ in range(4)) for _ in range(4))
            db.execute("INSERT INTO codes VALUES (?, ?)", (options.name, code))
            print(f"Access code for {options.name}: {code}")
        elif options.command == "remove-code":
            if not db.execute("DELETE FROM codes WHERE name = ?", (options.name,)).rowcount:
                parser.error(f"{options.name} has no code.")
            print(f"Removed the access code for {options.name}.")
        elif options.command == "codes":
            for row in db.execute("SELECT * FROM codes ORDER BY name"):
                print(f"{row['name']}: {row['code']}")
        elif options.command == "history":
            for row in db.execute("SELECT * FROM plans WHERE name = ? ORDER BY version DESC", (options.name,)):
                moment = time.strftime("%Y-%m-%d %H:%M UTC", time.gmtime(row["uploaded_at"] / 1000))
                entries = row["plan"].count("\nentry=")
                print(f"{row['version']:>5}  {moment}  {entries:>3} entries  {row['device']}")
        elif options.command == "restore":
            row = db.execute("SELECT * FROM plans WHERE name = ? AND version = ?",
                             (options.name, options.version)).fetchone()
            if row is None:
                parser.error(f"{options.name} has no version {options.version}.")
            stored = store(db, options.name, row["device"], row["plan"])
            print(f"Version {options.version} is now the latest plan, as version {stored['version']}.")


if __name__ == "__main__":
    main()
