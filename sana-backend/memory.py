import sqlite3
from pathlib import Path
from contextlib import contextmanager

DB_PATH = Path(__file__).resolve().parent / "sana_memory.db"


@contextmanager
def get_connection():

    conn = sqlite3.connect(DB_PATH, timeout=10)
    conn.row_factory = sqlite3.Row

    try:
        yield conn
        conn.commit()

    except Exception:
        conn.rollback()
        raise

    finally:
        conn.close()


def initialize_memory():

    with get_connection() as conn:

        conn.execute("""
            CREATE TABLE IF NOT EXISTS memories (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                category TEXT NOT NULL,
                memory_key TEXT NOT NULL UNIQUE,
                memory_value TEXT NOT NULL,
                created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
                updated_at DATETIME DEFAULT CURRENT_TIMESTAMP
            )
        """)

        conn.execute("""
            CREATE TABLE IF NOT EXISTS conversations (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                role TEXT NOT NULL,
                message TEXT NOT NULL,
                created_at DATETIME DEFAULT CURRENT_TIMESTAMP
            )
        """)


def save_memory(category, key, value):

    with get_connection() as conn:

        conn.execute("""
            INSERT INTO memories
            (category, memory_key, memory_value)
            VALUES (?, ?, ?)

            ON CONFLICT(memory_key)
            DO UPDATE SET
                category = excluded.category,
                memory_value = excluded.memory_value,
                updated_at = CURRENT_TIMESTAMP
        """, (category, key, value))


def get_memory(key):

    with get_connection() as conn:

        row = conn.execute("""
            SELECT memory_value
            FROM memories
            WHERE memory_key = ?
        """, (key,)).fetchone()

        return row["memory_value"] if row else None


def get_all_memories():

    with get_connection() as conn:

        rows = conn.execute("""
            SELECT *
            FROM memories
            ORDER BY updated_at DESC
        """).fetchall()

        return [dict(row) for row in rows]


def delete_memory(key):

    with get_connection() as conn:

        conn.execute("""
            DELETE FROM memories
            WHERE memory_key = ?
        """, (key,))


def save_conversation(role, message):

    if role not in ("user", "assistant"):
        raise ValueError("Invalid conversation role")

    with get_connection() as conn:

        conn.execute("""
            INSERT INTO conversations
            (role, message)
            VALUES (?, ?)
        """, (role, message))


def get_recent_conversations(limit=20):

    with get_connection() as conn:

        rows = conn.execute("""
            SELECT role, message, created_at
            FROM conversations
            ORDER BY id DESC
            LIMIT ?
        """, (limit,)).fetchall()

        return [dict(row) for row in reversed(rows)]


def build_memory_context():

    memories = get_all_memories()

    if not memories:
        return "No saved memories yet."

    context = []

    for memory in memories:

        context.append(
            f"{memory['category']} - "
            f"{memory['memory_key']}: "
            f"{memory['memory_value']}"
        )

    return "\n".join(context)


def clear_conversations():

    with get_connection() as conn:

        conn.execute("DELETE FROM conversations")


def clear_all_memories():

    with get_connection() as conn:

        conn.execute("DELETE FROM memories")


if __name__ == "__main__":

    initialize_memory()

    print("SANA Memory System Initialized")
    print("SQLite Database Created Successfully")
    print("Database Location:", DB_PATH)
    print("Memory System is Ready")