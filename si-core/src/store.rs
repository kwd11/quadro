//! si-core.db: sessions, messages, memory facts, OCR'd documents and the action log,
//! with FTS5 full-text search over all of them.
use rusqlite::{params, Connection};
use std::sync::Mutex;

#[derive(Debug, thiserror::Error, uniffi::Error)]
#[uniffi(flat_error)]
pub enum StoreError {
    #[error("database: {0}")]
    Db(#[from] rusqlite::Error),
}
type R<T> = Result<T, StoreError>;

#[derive(Debug, Clone, uniffi::Record)]
pub struct ChatMessage { pub id: i64, pub session: i64, pub role: String, pub text: String, pub at: i64 }
#[derive(Debug, Clone, uniffi::Record)]
pub struct Session { pub id: i64, pub title: String, pub at: i64 }
#[derive(Debug, Clone, uniffi::Record)]
pub struct Fact { pub id: i64, pub text: String, pub at: i64 }
#[derive(Debug, Clone, uniffi::Record)]
pub struct DocHit { pub id: i64, pub name: String, pub snippet: String }
#[derive(Debug, Clone, uniffi::Record)]
pub struct Routine { pub id: i64, pub name: String, pub steps: String }
#[derive(Debug, Clone, uniffi::Record)]
pub struct LogEntry { pub id: i64, pub tool: String, pub detail: String, pub tier: String, pub outcome: String, pub at: i64 }

const SCHEMA: &str = "
PRAGMA journal_mode=WAL;
PRAGMA foreign_keys=ON;
CREATE TABLE IF NOT EXISTS sessions(id INTEGER PRIMARY KEY, title TEXT NOT NULL, at INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS messages(id INTEGER PRIMARY KEY, session INTEGER NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, role TEXT NOT NULL, text TEXT NOT NULL, at INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS messages_session ON messages(session);
CREATE TABLE IF NOT EXISTS facts(id INTEGER PRIMARY KEY, text TEXT NOT NULL UNIQUE, at INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS docs(id INTEGER PRIMARY KEY, name TEXT NOT NULL, body TEXT NOT NULL, at INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS routines(id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE COLLATE NOCASE, steps TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS log(id INTEGER PRIMARY KEY, tool TEXT NOT NULL, detail TEXT NOT NULL, tier TEXT NOT NULL, outcome TEXT NOT NULL, at INTEGER NOT NULL);
CREATE VIRTUAL TABLE IF NOT EXISTS messages_fts USING fts5(text, content='messages', content_rowid='id', tokenize='unicode61 remove_diacritics 2');
CREATE VIRTUAL TABLE IF NOT EXISTS facts_fts USING fts5(text, content='facts', content_rowid='id', tokenize='unicode61 remove_diacritics 2');
CREATE VIRTUAL TABLE IF NOT EXISTS docs_fts USING fts5(name, body, content='docs', content_rowid='id', tokenize='unicode61 remove_diacritics 2');
CREATE TRIGGER IF NOT EXISTS messages_ai AFTER INSERT ON messages BEGIN INSERT INTO messages_fts(rowid,text) VALUES(new.id,new.text); END;
CREATE TRIGGER IF NOT EXISTS messages_ad AFTER DELETE ON messages BEGIN INSERT INTO messages_fts(messages_fts,rowid,text) VALUES('delete',old.id,old.text); END;
CREATE TRIGGER IF NOT EXISTS facts_ai AFTER INSERT ON facts BEGIN INSERT INTO facts_fts(rowid,text) VALUES(new.id,new.text); END;
CREATE TRIGGER IF NOT EXISTS facts_ad AFTER DELETE ON facts BEGIN INSERT INTO facts_fts(facts_fts,rowid,text) VALUES('delete',old.id,old.text); END;
CREATE TRIGGER IF NOT EXISTS docs_ai AFTER INSERT ON docs BEGIN INSERT INTO docs_fts(rowid,name,body) VALUES(new.id,new.name,new.body); END;
CREATE TRIGGER IF NOT EXISTS docs_ad AFTER DELETE ON docs BEGIN INSERT INTO docs_fts(docs_fts,rowid,name,body) VALUES('delete',old.id,old.name,old.body); END;
";

/// Turn free text into a safe FTS5 query: quoted prefix terms joined by OR.
fn fts_query(q: &str) -> String {
    q.split(|c: char| !c.is_alphanumeric())
        .filter(|w| !w.is_empty())
        .take(12)
        .map(|w| format!("\"{w}\"*"))
        .collect::<Vec<_>>()
        .join(" OR ")
}

#[derive(uniffi::Object)]
pub struct MemoryStore { db: Mutex<Connection> }

impl MemoryStore {
    fn db(&self) -> std::sync::MutexGuard<'_, Connection> {
        self.db.lock().unwrap_or_else(|e| e.into_inner())
    }
}

#[uniffi::export]
impl MemoryStore {
    #[uniffi::constructor]
    pub fn open(path: String) -> R<Self> {
        let c = Connection::open(path)?;
        c.execute_batch(SCHEMA)?;
        Ok(Self { db: Mutex::new(c) })
    }

    pub fn new_session(&self, title: String, at: i64) -> R<i64> {
        let c = self.db();
        c.execute("INSERT INTO sessions(title,at) VALUES(?1,?2)", params![title, at])?;
        Ok(c.last_insert_rowid())
    }

    pub fn add_message(&self, session: i64, role: String, text: String, at: i64) -> R<i64> {
        let c = self.db();
        c.execute("INSERT INTO messages(session,role,text,at) VALUES(?1,?2,?3,?4)", params![session, role, text, at])?;
        Ok(c.last_insert_rowid())
    }

    pub fn sessions(&self, limit: u32) -> R<Vec<Session>> {
        let c = self.db();
        let mut s = c.prepare("SELECT id,title,at FROM sessions ORDER BY id DESC LIMIT ?1")?;
        let v = s.query_map([limit], |r| Ok(Session { id: r.get(0)?, title: r.get(1)?, at: r.get(2)? }))?.collect::<Result<_, _>>()?;
        Ok(v)
    }

    pub fn messages(&self, session: i64) -> R<Vec<ChatMessage>> {
        let c = self.db();
        let mut s = c.prepare("SELECT id,session,role,text,at FROM messages WHERE session=?1 ORDER BY id")?;
        let v = s.query_map([session], msg)?.collect::<Result<_, _>>()?;
        Ok(v)
    }

    pub fn delete_session(&self, id: i64) -> R<()> {
        self.db().execute("DELETE FROM sessions WHERE id=?1", [id])?;
        Ok(())
    }

    pub fn search_messages(&self, query: String, limit: u32) -> R<Vec<ChatMessage>> {
        let q = fts_query(&query);
        if q.is_empty() { return Ok(vec![]); }
        let c = self.db();
        let mut s = c.prepare("SELECT m.id,m.session,m.role,m.text,m.at FROM messages_fts f JOIN messages m ON m.id=f.rowid WHERE messages_fts MATCH ?1 ORDER BY bm25(messages_fts) LIMIT ?2")?;
        let v = s.query_map(params![q, limit], msg)?.collect::<Result<_, _>>()?;
        Ok(v)
    }

    pub fn remember(&self, text: String, at: i64) -> R<()> {
        self.db().execute("INSERT OR IGNORE INTO facts(text,at) VALUES(?1,?2)", params![text.trim(), at])?;
        Ok(())
    }

    pub fn facts(&self, limit: u32) -> R<Vec<Fact>> {
        let c = self.db();
        let mut s = c.prepare("SELECT id,text,at FROM facts ORDER BY id DESC LIMIT ?1")?;
        let v = s.query_map([limit], fact)?.collect::<Result<_, _>>()?;
        Ok(v)
    }

    pub fn search_facts(&self, query: String, limit: u32) -> R<Vec<Fact>> {
        let q = fts_query(&query);
        if q.is_empty() { return Ok(vec![]); }
        let c = self.db();
        let mut s = c.prepare("SELECT m.id,m.text,m.at FROM facts_fts f JOIN facts m ON m.id=f.rowid WHERE facts_fts MATCH ?1 ORDER BY bm25(facts_fts) LIMIT ?2")?;
        let v = s.query_map(params![q, limit], fact)?.collect::<Result<_, _>>()?;
        Ok(v)
    }

    pub fn forget(&self, id: i64) -> R<()> {
        self.db().execute("DELETE FROM facts WHERE id=?1", [id])?;
        Ok(())
    }

    pub fn add_doc(&self, name: String, body: String, at: i64) -> R<i64> {
        let c = self.db();
        c.execute("INSERT INTO docs(name,body,at) VALUES(?1,?2,?3)", params![name, body, at])?;
        Ok(c.last_insert_rowid())
    }

    pub fn search_docs(&self, query: String, limit: u32) -> R<Vec<DocHit>> {
        let q = fts_query(&query);
        if q.is_empty() { return Ok(vec![]); }
        let c = self.db();
        let mut s = c.prepare("SELECT d.id,d.name,snippet(docs_fts,1,'','','…',48) FROM docs_fts JOIN docs d ON d.id=docs_fts.rowid WHERE docs_fts MATCH ?1 ORDER BY bm25(docs_fts) LIMIT ?2")?;
        let v = s.query_map(params![q, limit], |r| Ok(DocHit { id: r.get(0)?, name: r.get(1)?, snippet: r.get(2)? }))?.collect::<Result<_, _>>()?;
        Ok(v)
    }

    pub fn docs(&self) -> R<Vec<DocHit>> {
        let c = self.db();
        let mut s = c.prepare("SELECT id,name,substr(body,1,120) FROM docs ORDER BY id DESC")?;
        let v = s.query_map([], |r| Ok(DocHit { id: r.get(0)?, name: r.get(1)?, snippet: r.get(2)? }))?.collect::<Result<_, _>>()?;
        Ok(v)
    }

    pub fn delete_doc(&self, id: i64) -> R<()> {
        self.db().execute("DELETE FROM docs WHERE id=?1", [id])?;
        Ok(())
    }

    /// Saving under an existing name replaces it.
    pub fn save_routine(&self, name: String, steps: String) -> R<()> {
        self.db().execute("INSERT INTO routines(name,steps) VALUES(?1,?2) ON CONFLICT(name) DO UPDATE SET steps=excluded.steps", params![name.trim(), steps.trim()])?;
        Ok(())
    }

    pub fn routines(&self) -> R<Vec<Routine>> {
        let c = self.db();
        let mut s = c.prepare("SELECT id,name,steps FROM routines ORDER BY name")?;
        let v = s.query_map([], |r| Ok(Routine { id: r.get(0)?, name: r.get(1)?, steps: r.get(2)? }))?.collect::<Result<_, _>>()?;
        Ok(v)
    }

    pub fn delete_routine(&self, id: i64) -> R<()> {
        self.db().execute("DELETE FROM routines WHERE id=?1", [id])?;
        Ok(())
    }

    pub fn log_action(&self, tool: String, detail: String, tier: String, outcome: String, at: i64) -> R<()> {
        let c = self.db();
        c.execute("INSERT INTO log(tool,detail,tier,outcome,at) VALUES(?1,?2,?3,?4,?5)", params![tool, detail, tier, outcome, at])?;
        c.execute("DELETE FROM log WHERE id <= (SELECT MAX(id) FROM log) - 1000", [])?;
        Ok(())
    }

    pub fn log(&self, limit: u32) -> R<Vec<LogEntry>> {
        let c = self.db();
        let mut s = c.prepare("SELECT id,tool,detail,tier,outcome,at FROM log ORDER BY id DESC LIMIT ?1")?;
        let v = s.query_map([limit], |r| Ok(LogEntry { id: r.get(0)?, tool: r.get(1)?, detail: r.get(2)?, tier: r.get(3)?, outcome: r.get(4)?, at: r.get(5)? }))?.collect::<Result<_, _>>()?;
        Ok(v)
    }
}

fn msg(r: &rusqlite::Row) -> rusqlite::Result<ChatMessage> {
    Ok(ChatMessage { id: r.get(0)?, session: r.get(1)?, role: r.get(2)?, text: r.get(3)?, at: r.get(4)? })
}
fn fact(r: &rusqlite::Row) -> rusqlite::Result<Fact> {
    Ok(Fact { id: r.get(0)?, text: r.get(1)?, at: r.get(2)? })
}

#[cfg(test)]
mod tests {
    use super::*;
    fn s() -> MemoryStore { MemoryStore::open(":memory:".into()).unwrap() }

    #[test]
    fn finds_messages_in_three_languages() {
        let m = s();
        let id = m.new_session("t".into(), 1).unwrap();
        for t in ["Book the flight to Warsaw", "Réserver l'hôtel à Sétif", "ذكرني بموعد الطبيب"] {
            m.add_message(id, "user".into(), t.into(), 1).unwrap();
        }
        assert_eq!(m.search_messages("warsaw".into(), 5).unwrap().len(), 1);
        assert_eq!(m.search_messages("setif".into(), 5).unwrap().len(), 1);
        assert_eq!(m.search_messages("الطبيب".into(), 5).unwrap().len(), 1);
    }

    #[test]
    fn hostile_query_text_is_harmless() {
        let m = s();
        for q in ["\"", "a\" OR *", "NEAR(", "();--", ""] { m.search_facts(q.into(), 5).unwrap(); }
    }

    #[test]
    fn deleted_things_leave_the_index() {
        let m = s();
        m.remember("wifi code is on the fridge".into(), 1).unwrap();
        m.remember("wifi code is on the fridge".into(), 2).unwrap();
        let f = m.search_facts("fridge".into(), 5).unwrap();
        assert_eq!(f.len(), 1);
        m.forget(f[0].id).unwrap();
        assert!(m.search_facts("fridge".into(), 5).unwrap().is_empty());
        let id = m.new_session("t".into(), 1).unwrap();
        m.add_message(id, "user".into(), "zebra".into(), 1).unwrap();
        m.delete_session(id).unwrap();
        assert!(m.search_messages("zebra".into(), 5).unwrap().is_empty());
    }

    #[test]
    fn routine_names_are_unique_whatever_the_case() {
        let m = s();
        m.save_routine("Car mode".into(), "a".into()).unwrap();
        m.save_routine("car mode ".into(), "b".into()).unwrap();
        let r = m.routines().unwrap();
        assert_eq!((r.len(), r[0].steps.as_str()), (1, "b"));
    }

    #[test]
    fn doc_search_returns_a_snippet() {
        let m = s();
        m.add_doc("invoice.pdf".into(), "Total amount due 4500 DZD before Sunday".into(), 1).unwrap();
        assert!(m.search_docs("amount".into(), 3).unwrap()[0].snippet.contains("4500"));
    }
}
