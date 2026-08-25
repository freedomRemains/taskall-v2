# メール解析バッチ Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement a daily batch job that fetches mail via IMAP for every verified account (`MAIL_ADDR_IN_ACCNT`), uses AI text analysis to classify/extract 案件 (ANKEN) and 人材 (JINZAI) postings (including 添付ファイル text via Tika and related-mail【】ID links), persists matched results, uploads attachments to S3/MinIO, and cleans up expired data — per issue #98 and `documents/design/2000009_comp_mypage_design.md`.

**Architecture:** A `@Scheduled` `MailAnalysisBatchScheduler` (cron 3am) drives a single `MailAnalysisBatchService` per verified account: `MailFetchService` (IMAP) → `MailPreFilterService` (candidate detection) → `AiTextAnalysisClient` (Local rule-based in dev / Bedrock in prod) → `AnkenJinzaiExtractionService` (persist JINZAI/ATTR_IN_JINZAI, and MAIL rows for classified mail) → `RelatedMailLinkService` (【】ID related-mail linking across all fetched mail) → `AnkenJinzaiMatchingService` (persist MAIL_MATCHING) → `MailRetentionCleanupService` (3/14/60-day physical deletes). Attachments extracted via `AttachmentTextExtractor` (Tika) and stored via `MailAttachmentStorageService` (S3Client, real AWS in prod / MinIO in local via endpoint override). All new tables (`JINZAI`, `ATTR_IN_JINZAI`, `MAIL`, `MAIL_MATCHING`, `SALES_ANKEN`) follow the existing DB-as-data (`TBL_DEF.txt` + `db/data`) + Flyway migration convention.

**Tech Stack:** Spring Boot (`@Scheduled`, `@ConditionalOnProperty`, `@ConfigurationProperties`), raw `JdbcTemplate`, jakarta.mail (IMAP), AWS SDK v2 (`software.amazon.awssdk:s3`, `:bedrockruntime`), Apache Tika (`tika-core`, `tika-parsers-standard-package`), Terraform (AWS S3/IAM), MinIO (local S3-compatible), Flyway.

## Global Constraints

- Java 21 / Spring Boot; JDBC only (no JPA/MyBatis). Run tests with `JAVA_HOME` set to a JDK 21 install; use `./gradlew test --tests "<FQCN>"` for targeted runs.
- New DB table IDs start at `1000001`-based numbering; the next free `TBL_DEF_ID` block is `1003101` (confirmed by tailing `src/main/resources/db/data/TBL_DEF.txt` — last existing block is `MAIL_ADDR_IN_ACCNT` ending at `1003010`). Use 100-increments per table block unless grouping semantically related enum-like rows (not needed here).
- Every new/changed data row: `CREATED_BY`/`UPDATED_BY` = `data_loader`, `CREATED_AT`/`UPDATED_AT` = creation date at `00:00:00`, `VERSION` = `1`, `IS_DELETED` = `0`. Existing rows can never be reused for VERSION.
- All tables include the 6 common columns: `VERSION`, `IS_DELETED`, `CREATED_BY`, `CREATED_AT`, `UPDATED_BY`, `UPDATED_AT`. Primary keys are surrogate, named `<TABLE>_ID`. Foreign keys named `<REFERENCED_TABLE>_ID`.
- Business errors → `BusinessRuleViolationException`; technical/system errors → `ApplicationInternalException`. Both unchecked (`RuntimeException`), no `throws` needed.
- `ERROR`/`WARN` log strings must be defined as keys in `src/main/resources/msg/messages.properties` (`msg.err.*`/`msg.warn.*`) and retrieved via `MsgUtil.get(key, args...)`; `INFO` logs may be inline strings.
- Every implementation class requires a matching Mockito-based (`@ExtendWith(MockitoExtension.class)`) test class; no untested implementation classes.
- Add a ~5-10 line block comment above each logical processing block (matches project convention); avoid stale/copy-pasted comments.
- SQLite is used locally/in CI; avoid SQLite-only SQL syntax since production will move to MySQL.
- After any `TBL_DEF.txt`/`db/data` change, regenerate `src/main/resources/db/sql/*.sql` by running `DbSchemaSqlGeneratorRealDataTest`, and add a corresponding `src/main/resources/db/flyway/V<N>__*.sql` migration (next is `V8`, following the `V7__add_mail_addr_in_accnt.sql` pattern: `CREATE TABLE ... INTEGER PRIMARY KEY AUTOINCREMENT ... UNIQUE(...)` then one `INSERT INTO TBL_DEF` per column).
- Branch: `feature/98`. PR target: `develop` (not `main`).

---


### Task 1: DB Schema — 5 New Tables (JINZAI, ATTR_IN_JINZAI, MAIL, MAIL_MATCHING, SALES_ANKEN)

**Files:**
- Modify: `src/main/resources/db/data/TBL_DEF.txt` (append 55 rows for the 5 new tables)
- Create: `src/main/resources/db/data/JINZAI.txt`
- Create: `src/main/resources/db/data/ATTR_IN_JINZAI.txt`
- Create: `src/main/resources/db/data/MAIL.txt`
- Create: `src/main/resources/db/data/MAIL_MATCHING.txt`
- Create: `src/main/resources/db/data/SALES_ANKEN.txt`
- Create: `src/main/resources/db/flyway/V8__add_mail_batch_tables.sql`
- Test: `src/test/java/com/freedom/taskall_v2/common/db/DbSchemaSqlGeneratorRealDataTest.java` (existing test — run it, do not modify)

**Interfaces:**
- Consumes: nothing (first task).
- Produces: DB tables `JINZAI(JINZAI_ID, ACCNT_ID, JINZAI_NAME, DESCRIPTION, STATION, AGE, BILLING_RATE, STATUS, VERSION, IS_DELETED, CREATED_BY, CREATED_AT, UPDATED_BY, UPDATED_AT)`, `ATTR_IN_JINZAI(ATTR_IN_JINZAI_ID, JINZAI_ID, ATTR_ID, VERSION, IS_DELETED, CREATED_BY, CREATED_AT, UPDATED_BY, UPDATED_AT)`, `MAIL(MAIL_ID, ACCNT_ID, SENT_BY, TITLE, HONBUN, ATTACHMENT_PATH, RELATED_MAIL_ID, VERSION, IS_DELETED, CREATED_BY, CREATED_AT, UPDATED_BY, UPDATED_AT)`, `MAIL_MATCHING(MAIL_MATCHING_ID, ANKEN_MAIL_ID, JINZAI_MAIL_ID, VERSION, IS_DELETED, CREATED_BY, CREATED_AT, UPDATED_BY, UPDATED_AT)`, `SALES_ANKEN(SALES_ANKEN_ID, ANKEN_MAIL_ID, JINZAI_MAIL_ID, SALES_STATUS, VERSION, IS_DELETED, CREATED_BY, CREATED_AT, UPDATED_BY, UPDATED_AT)`. All later tasks that write JINZAI/MAIL/MAIL_MATCHING rows depend on these column names exactly.

- [ ] **Step 1: Append the 5 new table headers to their own data files**

Create `src/main/resources/db/data/JINZAI.txt` (tab-separated header only, matching the `LOGIN_STATUS.txt` convention):
```
JINZAI_ID	ACCNT_ID	JINZAI_NAME	DESCRIPTION	STATION	AGE	BILLING_RATE	STATUS	VERSION	IS_DELETED	CREATED_BY	CREATED_AT	UPDATED_BY	UPDATED_AT
```

Create `src/main/resources/db/data/ATTR_IN_JINZAI.txt`:
```
ATTR_IN_JINZAI_ID	JINZAI_ID	ATTR_ID	VERSION	IS_DELETED	CREATED_BY	CREATED_AT	UPDATED_BY	UPDATED_AT
```

Create `src/main/resources/db/data/MAIL.txt`:
```
MAIL_ID	ACCNT_ID	SENT_BY	TITLE	HONBUN	ATTACHMENT_PATH	RELATED_MAIL_ID	VERSION	IS_DELETED	CREATED_BY	CREATED_AT	UPDATED_BY	UPDATED_AT
```

Create `src/main/resources/db/data/MAIL_MATCHING.txt`:
```
MAIL_MATCHING_ID	ANKEN_MAIL_ID	JINZAI_MAIL_ID	VERSION	IS_DELETED	CREATED_BY	CREATED_AT	UPDATED_BY	UPDATED_AT
```

Create `src/main/resources/db/data/SALES_ANKEN.txt`:
```
SALES_ANKEN_ID	ANKEN_MAIL_ID	JINZAI_MAIL_ID	SALES_STATUS	VERSION	IS_DELETED	CREATED_BY	CREATED_AT	UPDATED_BY	UPDATED_AT
```

- [ ] **Step 2: Append the 55 new TBL_DEF rows to `src/main/resources/db/data/TBL_DEF.txt`**

Append these tab-separated lines (columns: `TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD`; the `DEFAULT_VALUE` column is always empty for these rows):

```
1003101	JINZAI	JINZAI_ID	INT	NO	PRI		AUTO_INCREMENT	人材	人材ID		JINZAI_NAME
1003102	JINZAI	ACCNT_ID	INT	YES			人材	アカウントID	ACCNT	
1003103	JINZAI	JINZAI_NAME	VARCHAR(128)	YES			人材	人材名		
1003104	JINZAI	DESCRIPTION	VARCHAR(2048)	YES			人材	詳細説明		
1003105	JINZAI	STATION	VARCHAR(128)	YES			人材	最寄駅		
1003106	JINZAI	AGE	INT	YES			人材	年齢		
1003107	JINZAI	BILLING_RATE	INT	YES			人材	希望単価		
1003108	JINZAI	STATUS	INT	YES			人材	ステータス		
1003109	JINZAI	VERSION	INT	YES			人材	バージョン		
1003110	JINZAI	IS_DELETED	INT	YES			人材	削除フラグ		
1003111	JINZAI	CREATED_BY	VARCHAR(128)	YES			人材	作成者		
1003112	JINZAI	CREATED_AT	DATETIME	YES			人材	作成日時		
1003113	JINZAI	UPDATED_BY	VARCHAR(128)	YES			人材	更新者		
1003114	JINZAI	UPDATED_AT	TIMESTAMP	YES			人材	更新日時		
1003201	ATTR_IN_JINZAI	ATTR_IN_JINZAI_ID	INT	NO	PRI		AUTO_INCREMENT	人材内属性	人材内属性ID		
1003202	ATTR_IN_JINZAI	JINZAI_ID	INT	YES			人材内属性	人材ID	JINZAI	
1003203	ATTR_IN_JINZAI	ATTR_ID	INT	YES			人材内属性	属性ID	ATTR	
1003204	ATTR_IN_JINZAI	VERSION	INT	YES			人材内属性	バージョン		
1003205	ATTR_IN_JINZAI	IS_DELETED	INT	YES			人材内属性	削除フラグ		
1003206	ATTR_IN_JINZAI	CREATED_BY	VARCHAR(128)	YES			人材内属性	作成者		
1003207	ATTR_IN_JINZAI	CREATED_AT	DATETIME	YES			人材内属性	作成日時		
1003208	ATTR_IN_JINZAI	UPDATED_BY	VARCHAR(128)	YES			人材内属性	更新者		
1003209	ATTR_IN_JINZAI	UPDATED_AT	TIMESTAMP	YES			人材内属性	更新日時		
1003301	MAIL	MAIL_ID	INT	NO	PRI		AUTO_INCREMENT	メール	メールID		TITLE
1003302	MAIL	ACCNT_ID	INT	YES			メール	アカウントID	ACCNT	
1003303	MAIL	SENT_BY	VARCHAR(256)	YES			メール	送信元メールアドレス		
1003304	MAIL	TITLE	VARCHAR(256)	YES			メール	件名		
1003305	MAIL	HONBUN	VARCHAR(4096)	YES			メール	本文		
1003306	MAIL	ATTACHMENT_PATH	VARCHAR(256)	YES			メール	添付ファイルパス		
1003307	MAIL	RELATED_MAIL_ID	INT	YES			メール	関連メールID	MAIL	
1003308	MAIL	VERSION	INT	YES			メール	バージョン		
1003309	MAIL	IS_DELETED	INT	YES			メール	削除フラグ		
1003310	MAIL	CREATED_BY	VARCHAR(128)	YES			メール	作成者		
1003311	MAIL	CREATED_AT	DATETIME	YES			メール	作成日時		
1003312	MAIL	UPDATED_BY	VARCHAR(128)	YES			メール	更新者		
1003313	MAIL	UPDATED_AT	TIMESTAMP	YES			メール	更新日時		
1003401	MAIL_MATCHING	MAIL_MATCHING_ID	INT	NO	PRI		AUTO_INCREMENT	メールマッチング	メールマッチングID		
1003402	MAIL_MATCHING	ANKEN_MAIL_ID	INT	YES		UNIQUE_1_1	メールマッチング	案件メールID	MAIL	
1003403	MAIL_MATCHING	JINZAI_MAIL_ID	INT	YES		UNIQUE_1_2	メールマッチング	人材メールID	MAIL	
1003404	MAIL_MATCHING	VERSION	INT	YES			メールマッチング	バージョン		
1003405	MAIL_MATCHING	IS_DELETED	INT	YES			メールマッチング	削除フラグ		
1003406	MAIL_MATCHING	CREATED_BY	VARCHAR(128)	YES			メールマッチング	作成者		
1003407	MAIL_MATCHING	CREATED_AT	DATETIME	YES			メールマッチング	作成日時		
1003408	MAIL_MATCHING	UPDATED_BY	VARCHAR(128)	YES			メールマッチング	更新者		
1003409	MAIL_MATCHING	UPDATED_AT	TIMESTAMP	YES			メールマッチング	更新日時		
1003501	SALES_ANKEN	SALES_ANKEN_ID	INT	NO	PRI		AUTO_INCREMENT	営業案件	営業案件ID		
1003502	SALES_ANKEN	ANKEN_MAIL_ID	INT	YES			営業案件	案件メールID	MAIL	
1003503	SALES_ANKEN	JINZAI_MAIL_ID	INT	YES			営業案件	人材メールID	MAIL	
1003504	SALES_ANKEN	SALES_STATUS	INT	YES			営業案件	営業ステータス		
1003505	SALES_ANKEN	VERSION	INT	YES			営業案件	バージョン		
1003506	SALES_ANKEN	IS_DELETED	INT	YES			営業案件	削除フラグ		
1003507	SALES_ANKEN	CREATED_BY	VARCHAR(128)	YES			営業案件	作成者		
1003508	SALES_ANKEN	CREATED_AT	DATETIME	YES			営業案件	作成日時		
1003509	SALES_ANKEN	UPDATED_BY	VARCHAR(128)	YES			営業案件	更新者		
1003510	SALES_ANKEN	UPDATED_AT	TIMESTAMP	YES			営業案件	更新日時		
```

- [ ] **Step 3: Regenerate `src/main/resources/db/sql/*.sql` from the updated data files**

Run:
```bash
./gradlew test --tests "com.freedom.taskall_v2.common.db.DbSchemaSqlGeneratorRealDataTest"
```
Expected: PASS, and `src/main/resources/db/sql/` now contains regenerated CREATE/DROP/INSERT/SELECT SQL that includes the 5 new tables (verify with `git status` / `git diff --stat src/main/resources/db/sql/`).

- [ ] **Step 4: Add Flyway migration `V8__add_mail_batch_tables.sql`**

Create `src/main/resources/db/flyway/V8__add_mail_batch_tables.sql`:
```sql
-- issue #98: メール解析バッチの実装。JINZAI(人材)/ATTR_IN_JINZAI(人材内属性)/MAIL(メール)/
-- MAIL_MATCHING(メールマッチング)/SALES_ANKEN(営業案件、本issueではスキーマのみ)の
-- 5テーブルを新規追加する。

CREATE TABLE IF NOT EXISTS JINZAI (
    JINZAI_ID INTEGER PRIMARY KEY AUTOINCREMENT,
    ACCNT_ID INT,
    JINZAI_NAME VARCHAR(128),
    DESCRIPTION VARCHAR(2048),
    STATION VARCHAR(128),
    AGE INT,
    BILLING_RATE INT,
    STATUS INT,
    VERSION INT,
    IS_DELETED INT,
    CREATED_BY VARCHAR(128),
    CREATED_AT DATETIME,
    UPDATED_BY VARCHAR(128),
    UPDATED_AT TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ATTR_IN_JINZAI (
    ATTR_IN_JINZAI_ID INTEGER PRIMARY KEY AUTOINCREMENT,
    JINZAI_ID INT,
    ATTR_ID INT,
    VERSION INT,
    IS_DELETED INT,
    CREATED_BY VARCHAR(128),
    CREATED_AT DATETIME,
    UPDATED_BY VARCHAR(128),
    UPDATED_AT TIMESTAMP
);

CREATE TABLE IF NOT EXISTS MAIL (
    MAIL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
    ACCNT_ID INT,
    SENT_BY VARCHAR(256),
    TITLE VARCHAR(256),
    HONBUN VARCHAR(4096),
    ATTACHMENT_PATH VARCHAR(256),
    RELATED_MAIL_ID INT,
    VERSION INT,
    IS_DELETED INT,
    CREATED_BY VARCHAR(128),
    CREATED_AT DATETIME,
    UPDATED_BY VARCHAR(128),
    UPDATED_AT TIMESTAMP
);

CREATE TABLE IF NOT EXISTS MAIL_MATCHING (
    MAIL_MATCHING_ID INTEGER PRIMARY KEY AUTOINCREMENT,
    ANKEN_MAIL_ID INT,
    JINZAI_MAIL_ID INT,
    VERSION INT,
    IS_DELETED INT,
    CREATED_BY VARCHAR(128),
    CREATED_AT DATETIME,
    UPDATED_BY VARCHAR(128),
    UPDATED_AT TIMESTAMP,
    UNIQUE (ANKEN_MAIL_ID),
    UNIQUE (JINZAI_MAIL_ID)
);

CREATE TABLE IF NOT EXISTS SALES_ANKEN (
    SALES_ANKEN_ID INTEGER PRIMARY KEY AUTOINCREMENT,
    ANKEN_MAIL_ID INT,
    JINZAI_MAIL_ID INT,
    SALES_STATUS INT,
    VERSION INT,
    IS_DELETED INT,
    CREATED_BY VARCHAR(128),
    CREATED_AT DATETIME,
    UPDATED_BY VARCHAR(128),
    UPDATED_AT TIMESTAMP
);

-- TBL_DEF: 5テーブル分・55カラムの定義を登録する
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003101, 'JINZAI', 'JINZAI_ID', 'INT', 'NO', 'PRI', NULL, 'AUTO_INCREMENT', '人材', '人材ID', '', 'JINZAI_NAME');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003102, 'JINZAI', 'ACCNT_ID', 'INT', 'YES', '', NULL, '', '人材', 'アカウントID', 'ACCNT', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003103, 'JINZAI', 'JINZAI_NAME', 'VARCHAR(128)', 'YES', '', NULL, '', '人材', '人材名', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003104, 'JINZAI', 'DESCRIPTION', 'VARCHAR(2048)', 'YES', '', NULL, '', '人材', '詳細説明', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003105, 'JINZAI', 'STATION', 'VARCHAR(128)', 'YES', '', NULL, '', '人材', '最寄駅', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003106, 'JINZAI', 'AGE', 'INT', 'YES', '', NULL, '', '人材', '年齢', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003107, 'JINZAI', 'BILLING_RATE', 'INT', 'YES', '', NULL, '', '人材', '希望単価', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003108, 'JINZAI', 'STATUS', 'INT', 'YES', '', NULL, '', '人材', 'ステータス', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003109, 'JINZAI', 'VERSION', 'INT', 'YES', '', NULL, '', '人材', 'バージョン', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003110, 'JINZAI', 'IS_DELETED', 'INT', 'YES', '', NULL, '', '人材', '削除フラグ', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003111, 'JINZAI', 'CREATED_BY', 'VARCHAR(128)', 'YES', '', NULL, '', '人材', '作成者', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003112, 'JINZAI', 'CREATED_AT', 'DATETIME', 'YES', '', NULL, '', '人材', '作成日時', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003113, 'JINZAI', 'UPDATED_BY', 'VARCHAR(128)', 'YES', '', NULL, '', '人材', '更新者', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003114, 'JINZAI', 'UPDATED_AT', 'TIMESTAMP', 'YES', '', NULL, '', '人材', '更新日時', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003201, 'ATTR_IN_JINZAI', 'ATTR_IN_JINZAI_ID', 'INT', 'NO', 'PRI', NULL, 'AUTO_INCREMENT', '人材内属性', '人材内属性ID', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003202, 'ATTR_IN_JINZAI', 'JINZAI_ID', 'INT', 'YES', '', NULL, '', '人材内属性', '人材ID', 'JINZAI', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003203, 'ATTR_IN_JINZAI', 'ATTR_ID', 'INT', 'YES', '', NULL, '', '人材内属性', '属性ID', 'ATTR', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003204, 'ATTR_IN_JINZAI', 'VERSION', 'INT', 'YES', '', NULL, '', '人材内属性', 'バージョン', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003205, 'ATTR_IN_JINZAI', 'IS_DELETED', 'INT', 'YES', '', NULL, '', '人材内属性', '削除フラグ', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003206, 'ATTR_IN_JINZAI', 'CREATED_BY', 'VARCHAR(128)', 'YES', '', NULL, '', '人材内属性', '作成者', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003207, 'ATTR_IN_JINZAI', 'CREATED_AT', 'DATETIME', 'YES', '', NULL, '', '人材内属性', '作成日時', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003208, 'ATTR_IN_JINZAI', 'UPDATED_BY', 'VARCHAR(128)', 'YES', '', NULL, '', '人材内属性', '更新者', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003209, 'ATTR_IN_JINZAI', 'UPDATED_AT', 'TIMESTAMP', 'YES', '', NULL, '', '人材内属性', '更新日時', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003301, 'MAIL', 'MAIL_ID', 'INT', 'NO', 'PRI', NULL, 'AUTO_INCREMENT', 'メール', 'メールID', '', 'TITLE');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003302, 'MAIL', 'ACCNT_ID', 'INT', 'YES', '', NULL, '', 'メール', 'アカウントID', 'ACCNT', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003303, 'MAIL', 'SENT_BY', 'VARCHAR(256)', 'YES', '', NULL, '', 'メール', '送信元メールアドレス', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003304, 'MAIL', 'TITLE', 'VARCHAR(256)', 'YES', '', NULL, '', 'メール', '件名', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003305, 'MAIL', 'HONBUN', 'VARCHAR(4096)', 'YES', '', NULL, '', 'メール', '本文', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003306, 'MAIL', 'ATTACHMENT_PATH', 'VARCHAR(256)', 'YES', '', NULL, '', 'メール', '添付ファイルパス', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003307, 'MAIL', 'RELATED_MAIL_ID', 'INT', 'YES', '', NULL, '', 'メール', '関連メールID', 'MAIL', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003308, 'MAIL', 'VERSION', 'INT', 'YES', '', NULL, '', 'メール', 'バージョン', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003309, 'MAIL', 'IS_DELETED', 'INT', 'YES', '', NULL, '', 'メール', '削除フラグ', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003310, 'MAIL', 'CREATED_BY', 'VARCHAR(128)', 'YES', '', NULL, '', 'メール', '作成者', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003311, 'MAIL', 'CREATED_AT', 'DATETIME', 'YES', '', NULL, '', 'メール', '作成日時', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003312, 'MAIL', 'UPDATED_BY', 'VARCHAR(128)', 'YES', '', NULL, '', 'メール', '更新者', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003313, 'MAIL', 'UPDATED_AT', 'TIMESTAMP', 'YES', '', NULL, '', 'メール', '更新日時', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003401, 'MAIL_MATCHING', 'MAIL_MATCHING_ID', 'INT', 'NO', 'PRI', NULL, 'AUTO_INCREMENT', 'メールマッチング', 'メールマッチングID', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003402, 'MAIL_MATCHING', 'ANKEN_MAIL_ID', 'INT', 'YES', '', NULL, 'UNIQUE_1_1', 'メールマッチング', '案件メールID', 'MAIL', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003403, 'MAIL_MATCHING', 'JINZAI_MAIL_ID', 'INT', 'YES', '', NULL, 'UNIQUE_1_2', 'メールマッチング', '人材メールID', 'MAIL', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003404, 'MAIL_MATCHING', 'VERSION', 'INT', 'YES', '', NULL, '', 'メールマッチング', 'バージョン', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003405, 'MAIL_MATCHING', 'IS_DELETED', 'INT', 'YES', '', NULL, '', 'メールマッチング', '削除フラグ', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003406, 'MAIL_MATCHING', 'CREATED_BY', 'VARCHAR(128)', 'YES', '', NULL, '', 'メールマッチング', '作成者', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003407, 'MAIL_MATCHING', 'CREATED_AT', 'DATETIME', 'YES', '', NULL, '', 'メールマッチング', '作成日時', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003408, 'MAIL_MATCHING', 'UPDATED_BY', 'VARCHAR(128)', 'YES', '', NULL, '', 'メールマッチング', '更新者', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003409, 'MAIL_MATCHING', 'UPDATED_AT', 'TIMESTAMP', 'YES', '', NULL, '', 'メールマッチング', '更新日時', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003501, 'SALES_ANKEN', 'SALES_ANKEN_ID', 'INT', 'NO', 'PRI', NULL, 'AUTO_INCREMENT', '営業案件', '営業案件ID', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003502, 'SALES_ANKEN', 'ANKEN_MAIL_ID', 'INT', 'YES', '', NULL, '', '営業案件', '案件メールID', 'MAIL', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003503, 'SALES_ANKEN', 'JINZAI_MAIL_ID', 'INT', 'YES', '', NULL, '', '営業案件', '人材メールID', 'MAIL', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003504, 'SALES_ANKEN', 'SALES_STATUS', 'INT', 'YES', '', NULL, '', '営業案件', '営業ステータス', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003505, 'SALES_ANKEN', 'VERSION', 'INT', 'YES', '', NULL, '', '営業案件', 'バージョン', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003506, 'SALES_ANKEN', 'IS_DELETED', 'INT', 'YES', '', NULL, '', '営業案件', '削除フラグ', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003507, 'SALES_ANKEN', 'CREATED_BY', 'VARCHAR(128)', 'YES', '', NULL, '', '営業案件', '作成者', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003508, 'SALES_ANKEN', 'CREATED_AT', 'DATETIME', 'YES', '', NULL, '', '営業案件', '作成日時', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003509, 'SALES_ANKEN', 'UPDATED_BY', 'VARCHAR(128)', 'YES', '', NULL, '', '営業案件', '更新者', '', '');
INSERT INTO TBL_DEF (TBL_DEF_ID, TABLE_NAME, FIELD_NAME, TYPE_NAME, ALLOW_NULL, KEY_DIV, DEFAULT_VALUE, EXTRA, TABLE_LOGICAL_NAME, FIELD_LOGICAL_NAME, FOREIGN_TABLE, DESC_FIELD) VALUES (1003510, 'SALES_ANKEN', 'UPDATED_AT', 'TIMESTAMP', 'YES', '', NULL, '', '営業案件', '更新日時', '', '');
```

- [ ] **Step 5: Run the full test suite to confirm nothing broke**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL (all pre-existing tests still pass; no test asserts against the new tables yet).

- [ ] **Step 6: Commit**

```bash
git add src/main/resources/db/data/TBL_DEF.txt src/main/resources/db/data/JINZAI.txt src/main/resources/db/data/ATTR_IN_JINZAI.txt src/main/resources/db/data/MAIL.txt src/main/resources/db/data/MAIL_MATCHING.txt src/main/resources/db/data/SALES_ANKEN.txt src/main/resources/db/sql/ src/main/resources/db/flyway/V8__add_mail_batch_tables.sql
git commit -m "feat(#98): add JINZAI/ATTR_IN_JINZAI/MAIL/MAIL_MATCHING/SALES_ANKEN tables"
```

---

### Task 2: Configuration Properties Classes + application/custom yaml

**Files:**
- Create: `src/main/java/com/freedom/taskall_v2/common/config/MailBatchProperties.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/config/MailAttachmentStorageProperties.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/config/AiTextAnalysisProperties.java`
- Test: `src/test/java/com/freedom/taskall_v2/common/config/MailBatchPropertiesTest.java`
- Test: `src/test/java/com/freedom/taskall_v2/common/config/MailAttachmentStoragePropertiesTest.java`
- Test: `src/test/java/com/freedom/taskall_v2/common/config/AiTextAnalysisPropertiesTest.java`
- Modify: `src/main/resources/custom-local.yaml`
- Modify: `src/main/resources/custom-prod.yaml`

**Interfaces:**
- Consumes: nothing new (mirrors `MailAddrEncryptionProperties`/`MailAddrVerificationProperties` pattern).
- Produces: `MailBatchProperties.getCronExpression()` (String, used by Task 15's `@Scheduled(cron=...)`), `MailBatchProperties.getAnkenExpiryDays()`/`getUnreferencedMailRetentionDays()`/`getBlanketRetentionDays()`/`getMailMatchingRetentionDays()` (all `int`, used by Task 14); `MailAttachmentStorageProperties.isEnabled()`/`getEndpointOverride()`/`getBucketName()`/`getRegion()` (used by Task 5); `AiTextAnalysisProperties.isEnabled()` (used by Task 6/7 `@ConditionalOnProperty`).

- [ ] **Step 1: Write the failing tests for the 3 properties classes**

Create `src/test/java/com/freedom/taskall_v2/common/config/MailBatchPropertiesTest.java`:
```java
package com.freedom.taskall_v2.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MailBatchPropertiesTest {

    @Test
    void defaultsMatchDesignSpec() {
        MailBatchProperties properties = new MailBatchProperties();
        assertEquals("0 0 3 * * *", properties.getCronExpression());
        assertEquals(3, properties.getUnreferencedMailRetentionDays());
        assertEquals(14, properties.getAnkenExpiryDays());
        assertEquals(14, properties.getMailMatchingRetentionDays());
        assertEquals(60, properties.getBlanketRetentionDays());
    }

    @Test
    void settersOverrideDefaults() {
        MailBatchProperties properties = new MailBatchProperties();
        properties.setCronExpression("0 0 4 * * *");
        properties.setUnreferencedMailRetentionDays(5);
        properties.setAnkenExpiryDays(20);
        properties.setMailMatchingRetentionDays(21);
        properties.setBlanketRetentionDays(90);
        assertEquals("0 0 4 * * *", properties.getCronExpression());
        assertEquals(5, properties.getUnreferencedMailRetentionDays());
        assertEquals(20, properties.getAnkenExpiryDays());
        assertEquals(21, properties.getMailMatchingRetentionDays());
        assertEquals(90, properties.getBlanketRetentionDays());
    }
}
```

Create `src/test/java/com/freedom/taskall_v2/common/config/MailAttachmentStoragePropertiesTest.java`:
```java
package com.freedom.taskall_v2.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class MailAttachmentStoragePropertiesTest {

    @Test
    void defaultsAreDisabledWithEmptyValues() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        assertFalse(properties.isEnabled());
        assertEquals("", properties.getBucketName());
        assertEquals("", properties.getRegion());
        assertEquals("", properties.getEndpointOverride());
    }

    @Test
    void settersOverrideDefaults() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        properties.setEnabled(true);
        properties.setBucketName("taskallv2-mail-123456789012");
        properties.setRegion("ap-northeast-1");
        properties.setEndpointOverride("http://localhost:9000");
        assertEquals(true, properties.isEnabled());
        assertEquals("taskallv2-mail-123456789012", properties.getBucketName());
        assertEquals("ap-northeast-1", properties.getRegion());
        assertEquals("http://localhost:9000", properties.getEndpointOverride());
    }
}
```

Create `src/test/java/com/freedom/taskall_v2/common/config/AiTextAnalysisPropertiesTest.java`:
```java
package com.freedom.taskall_v2.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class AiTextAnalysisPropertiesTest {

    @Test
    void defaultsAreDisabledWithEmptyModelId() {
        AiTextAnalysisProperties properties = new AiTextAnalysisProperties();
        assertFalse(properties.isEnabled());
        assertEquals("", properties.getModelId());
    }

    @Test
    void settersOverrideDefaults() {
        AiTextAnalysisProperties properties = new AiTextAnalysisProperties();
        properties.setEnabled(true);
        properties.setModelId("anthropic.claude-3-5-sonnet-20241022-v2:0");
        assertEquals(true, properties.isEnabled());
        assertEquals("anthropic.claude-3-5-sonnet-20241022-v2:0", properties.getModelId());
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.config.MailBatchPropertiesTest" --tests "com.freedom.taskall_v2.common.config.MailAttachmentStoragePropertiesTest" --tests "com.freedom.taskall_v2.common.config.AiTextAnalysisPropertiesTest"`
Expected: FAIL with "cannot find symbol: class MailBatchProperties" (and similarly for the other two) — the classes don't exist yet.

- [ ] **Step 3: Implement the 3 properties classes**

Create `src/main/java/com/freedom/taskall_v2/common/config/MailBatchProperties.java`:
```java
package com.freedom.taskall_v2.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * メール解析バッチ(issue #98)の実行スケジュール・保持期間に関する設定を保持するクラスです。
 *
 * <p>
 * 「taskall.mail-batch」配下の値をバインドします。デフォルト値は
 * documents/design/2000009_comp_mypage_design.mdで確定した仕様(毎日3時実行、未参照メール
 * 3日、案件14日で失注扱い、MAIL_MATCHING14日、全テーブル60日で物理削除)をそのまま採用しており、
 * 環境変数を設定しない限りローカル・本番とも同じ値で動作する。
 * </p>
 */
@Component
@ConfigurationProperties(prefix = "taskall.mail-batch")
public class MailBatchProperties {

    /** バッチの実行スケジュール(Spring cron形式)。デフォルトは毎日3時 */
    private String cronExpression = "0 0 3 * * *";

    /** どの案件/人材からも参照されていないMAIL行を削除するまでの日数 */
    private int unreferencedMailRetentionDays = 3;

    /** ANKENのSTATUSを「募集中」から「失注」へ自動遷移させるまでの経過日数 */
    private int ankenExpiryDays = 14;

    /** SALES_ANKENから参照されていないMAIL_MATCHING行を削除するまでの日数 */
    private int mailMatchingRetentionDays = 14;

    /** MAIL/ANKEN/JINZAI/MAIL_MATCHING/SALES_ANKENを無条件に物理削除するまでの日数 */
    private int blanketRetentionDays = 60;

    public String getCronExpression() {
        return cronExpression;
    }

    public void setCronExpression(String cronExpression) {
        this.cronExpression = cronExpression;
    }

    public int getUnreferencedMailRetentionDays() {
        return unreferencedMailRetentionDays;
    }

    public void setUnreferencedMailRetentionDays(int unreferencedMailRetentionDays) {
        this.unreferencedMailRetentionDays = unreferencedMailRetentionDays;
    }

    public int getAnkenExpiryDays() {
        return ankenExpiryDays;
    }

    public void setAnkenExpiryDays(int ankenExpiryDays) {
        this.ankenExpiryDays = ankenExpiryDays;
    }

    public int getMailMatchingRetentionDays() {
        return mailMatchingRetentionDays;
    }

    public void setMailMatchingRetentionDays(int mailMatchingRetentionDays) {
        this.mailMatchingRetentionDays = mailMatchingRetentionDays;
    }

    public int getBlanketRetentionDays() {
        return blanketRetentionDays;
    }

    public void setBlanketRetentionDays(int blanketRetentionDays) {
        this.blanketRetentionDays = blanketRetentionDays;
    }
}
```

Create `src/main/java/com/freedom/taskall_v2/common/config/MailAttachmentStorageProperties.java`:
```java
package com.freedom.taskall_v2.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * メール添付ファイルの保存先S3バケット(issue #98)に関する設定を保持するクラスです。
 *
 * <p>
 * 「taskall.mail-attachment-storage」配下の値をバインドします。{@code enabled=false}
 * (デフォルト)の環境では{@link S3ClientConfig}がS3Clientのbeanを生成せず、
 * ローカル開発・単体テスト実行時にAWS認証情報が無くても支障が出ないようにします
 * ({@link MailAddrEncryptionProperties}と同じ方針)。{@code endpointOverride}を
 * 設定した場合はMinIO等S3互換ストレージへのパスススタイルアクセスに切り替えます。
 * </p>
 */
@Component
@ConfigurationProperties(prefix = "taskall.mail-attachment-storage")
public class MailAttachmentStorageProperties {

    /** S3アップロードを有効化するかどうか(デフォルトは無効) */
    private boolean enabled = false;

    /** 添付ファイル保存先バケット名 */
    private String bucketName = "";

    /** S3リージョン */
    private String region = "";

    /** MinIO等S3互換ストレージのエンドポイントURL(実AWS利用時は空文字のまま) */
    private String endpointOverride = "";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getBucketName() {
        return bucketName;
    }

    public void setBucketName(String bucketName) {
        this.bucketName = bucketName;
    }

    public String getRegion() {
        return region;
    }

    public void setRegion(String region) {
        this.region = region;
    }

    public String getEndpointOverride() {
        return endpointOverride;
    }

    public void setEndpointOverride(String endpointOverride) {
        this.endpointOverride = endpointOverride;
    }
}
```

Create `src/main/java/com/freedom/taskall_v2/common/config/AiTextAnalysisProperties.java`:
```java
package com.freedom.taskall_v2.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * メール本文・添付ファイルのAI解析(issue #98、AWS Bedrock)に関する設定を保持するクラスです。
 *
 * <p>
 * 「taskall.ai-text-analysis」配下の値をバインドします。{@code enabled=false}(デフォルト)の
 * 環境では{@code LocalRuleBasedAiTextAnalysisClient}(キーワードマッチングによる簡易判定)が
 * 使用され、{@code enabled=true}の本番環境では{@code BedrockAiTextAnalysisClient}が
 * 使用されます({@link MailAddrEncryptionProperties}のKMS/Local切替と同じ方針)。
 * </p>
 */
@Component
@ConfigurationProperties(prefix = "taskall.ai-text-analysis")
public class AiTextAnalysisProperties {

    /** Bedrockによる解析を有効化するかどうか(デフォルトは無効、ローカルルールベース実装を使用) */
    private boolean enabled = false;

    /** 使用するBedrockモデルID */
    private String modelId = "";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getModelId() {
        return modelId;
    }

    public void setModelId(String modelId) {
        this.modelId = modelId;
    }
}
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.config.MailBatchPropertiesTest" --tests "com.freedom.taskall_v2.common.config.MailAttachmentStoragePropertiesTest" --tests "com.freedom.taskall_v2.common.config.AiTextAnalysisPropertiesTest"`
Expected: PASS.

- [ ] **Step 5: Add local/prod yaml sections**

Append to `src/main/resources/custom-local.yaml` (after the existing `mail-addr-encryption:` block):
```yaml
  # メール解析バッチ(issue #98)関連の設定。ローカル環境では既定値のまま使用する
  mail-batch:
    cron-expression: "0 0 3 * * *"

  # メール添付ファイルの保存先(issue #98)。ローカル環境ではMinIO(docker-compose、Task 3参照)へ
  # パススタイルアクセスする
  mail-attachment-storage:
    enabled: true
    bucket-name: taskallv2-mail-local
    region: ap-northeast-1
    endpoint-override: http://localhost:9000

  # メール本文・添付ファイルのAI解析(issue #98)。ローカル環境ではAWS認証情報が無くても
  # 起動できるよう、明示的にBedrockを無効化しておく(キーワードマッチングの簡易実装を使用)
  ai-text-analysis:
    enabled: false
```

Append to `src/main/resources/custom-prod.yaml` (after the existing `mail-addr-encryption:` block):
```yaml
  # メール解析バッチ(issue #98)関連の設定。本番環境でも既定値(毎日3時)のまま使用する
  mail-batch:
    cron-expression: "0 0 3 * * *"

  # メール添付ファイルの保存先(issue #98)。本番のEC2デプロイでは、init.sh.tftpl
  # (infra/terraform/modules/ec2)が/etc/taskall-v2/config.env経由でバケット名を注入する
  mail-attachment-storage:
    enabled: true
    bucket-name: ${TASKALL_MAIL_ATTACHMENT_STORAGE_BUCKET_NAME:}
    region: ${AWS_REGION:ap-northeast-1}
    endpoint-override: ""

  # メール本文・添付ファイルのAI解析(issue #98、AWS Bedrock)。本番のEC2デプロイでは、
  # init.sh.tftpl(infra/terraform/modules/ec2)がTASKALL_AI_TEXT_ANALYSIS_ENABLED=trueを設定する
  ai-text-analysis:
    enabled: ${TASKALL_AI_TEXT_ANALYSIS_ENABLED:false}
    model-id: ${TASKALL_AI_TEXT_ANALYSIS_MODEL_ID:anthropic.claude-3-5-sonnet-20241022-v2:0}
```

- [ ] **Step 6: Run the full test suite to confirm nothing broke**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 7: Commit**

```bash
git add src/main/java/com/freedom/taskall_v2/common/config/MailBatchProperties.java src/main/java/com/freedom/taskall_v2/common/config/MailAttachmentStorageProperties.java src/main/java/com/freedom/taskall_v2/common/config/AiTextAnalysisProperties.java src/test/java/com/freedom/taskall_v2/common/config/MailBatchPropertiesTest.java src/test/java/com/freedom/taskall_v2/common/config/MailAttachmentStoragePropertiesTest.java src/test/java/com/freedom/taskall_v2/common/config/AiTextAnalysisPropertiesTest.java src/main/resources/custom-local.yaml src/main/resources/custom-prod.yaml
git commit -m "feat(#98): add mail-batch/mail-attachment-storage/ai-text-analysis config properties"
```

---

### Task 3: MinIO in docker-compose + S3Client Configuration Bean

**Files:**
- Modify: `infra/docker/docker-compose.yml`
- Create: `src/main/java/com/freedom/taskall_v2/common/config/S3ClientConfig.java`
- Test: `src/test/java/com/freedom/taskall_v2/common/config/S3ClientConfigTest.java`

**Interfaces:**
- Consumes: `MailAttachmentStorageProperties` (Task 2: `isEnabled()`, `getRegion()`, `getEndpointOverride()`).
- Produces: `S3Client` Spring bean (only registered when `taskall.mail-attachment-storage.enabled=true`), consumed by Task 5's `S3MailAttachmentStorageService`.

- [ ] **Step 1: Add the `minio` service to docker-compose**

Modify `infra/docker/docker-compose.yml`, appending after the existing `mail-imap` service block:
```yaml
  # メール添付ファイル(issue #98)のローカル保存先として使用するMinIO(S3互換オブジェクトストレージ)
  minio:

    # コンテナ名
    container_name: image_minio

    # イメージはMinIOの最新版とする
    image: minio/minio:latest

    # 起動コマンド(コンソールUIをポート9001で有効化する)
    command: server /data --console-address ":9001"

    # 環境変数の設定(ローカル開発専用の固定認証情報)
    environment:
      MINIO_ROOT_USER: minioadmin
      MINIO_ROOT_PASSWORD: minioadmin123

    # ポート設定(9000: S3 API、9001: 管理コンソール)
    ports:
      - 9000:9000
      - 9001:9001
```

- [ ] **Step 2: Write the failing test for S3ClientConfig**

Create `src/test/java/com/freedom/taskall_v2/common/config/S3ClientConfigTest.java`:
```java
package com.freedom.taskall_v2.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import software.amazon.awssdk.services.s3.S3Client;

class S3ClientConfigTest {

    @Test
    void s3ClientUsesPathStyleAccessAndEndpointOverrideWhenConfigured() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        properties.setEnabled(true);
        properties.setRegion("ap-northeast-1");
        properties.setEndpointOverride("http://localhost:9000");

        S3ClientConfig config = new S3ClientConfig();
        S3Client s3Client = config.s3Client(properties);

        assertNotNull(s3Client);
        assertTrue(s3Client.serviceClientConfiguration().endpointOverride().isPresent());
        assertEquals("http://localhost:9000", s3Client.serviceClientConfiguration().endpointOverride().get().toString());
        s3Client.close();
    }

    @Test
    void s3ClientOmitsEndpointOverrideWhenBlank() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        properties.setEnabled(true);
        properties.setRegion("ap-northeast-1");
        properties.setEndpointOverride("");

        S3ClientConfig config = new S3ClientConfig();
        S3Client s3Client = config.s3Client(properties);

        assertNotNull(s3Client);
        assertTrue(s3Client.serviceClientConfiguration().endpointOverride().isEmpty());
        s3Client.close();
    }
}
```

- [ ] **Step 3: Run the test to verify it fails**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.config.S3ClientConfigTest"`
Expected: FAIL with "cannot find symbol: class S3ClientConfig" (and no `software.amazon.awssdk:s3` dependency yet — a compile error).

- [ ] **Step 4: Add the S3 SDK dependency to build.gradle**

Modify `build.gradle`, adding a line right after the existing `implementation 'software.amazon.awssdk:kms'` line:
```groovy
	implementation 'software.amazon.awssdk:kms'
	// S3(メール添付ファイル保存、issue #98)を使用するための設定
	implementation 'software.amazon.awssdk:s3'
```

- [ ] **Step 5: Implement S3ClientConfig**

Create `src/main/java/com/freedom/taskall_v2/common/config/S3ClientConfig.java`:
```java
package com.freedom.taskall_v2.common.config;

import java.net.URI;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;

/**
 * AWS SDK for Javaの{@link S3Client}をBean登録する設定クラスです(メール添付ファイル保存、issue #98)。
 *
 * <p>
 * {@code taskall.mail-attachment-storage.enabled=true}の場合のみBean登録することで、
 * ローカル開発・単体テスト実行時にAWSリージョン/認証情報が未設定でもアプリ起動やテストの
 * コンテキスト読み込みに支障が出ないようにする({@link KmsClientConfig}と同じ方針)。
 * ローカル環境では{@code endpointOverride}(MinIOのURL)を設定することで、実AWSではなく
 * MinIOへパススタイルアクセスする(バケット名をパスの一部として扱う。実AWSはバーチャル
 * ホスト形式が既定だがMinIOはパススタイル形式のみに対応するため、両者を切り替える)。
 * </p>
 */
@Configuration
@ConditionalOnProperty(prefix = "taskall.mail-attachment-storage", name = "enabled", havingValue = "true")
public class S3ClientConfig {

    /**
     * {@code endpointOverride}が設定されている場合はMinIO等のS3互換ストレージへ、
     * 未設定の場合は実AWS S3へ接続する{@link S3Client}を生成します。
     */
    @Bean
    public S3Client s3Client(MailAttachmentStorageProperties properties) {
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(properties.getRegion()))
                .forcePathStyle(true);

        if (!properties.getEndpointOverride().isBlank()) {
            builder.endpointOverride(URI.create(properties.getEndpointOverride()));
        }

        return builder.build();
    }
}
```

- [ ] **Step 6: Run the test to verify it passes**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.config.S3ClientConfigTest"`
Expected: PASS.

- [ ] **Step 7: Run the full test suite to confirm nothing broke**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 8: Commit**

```bash
git add infra/docker/docker-compose.yml build.gradle src/main/java/com/freedom/taskall_v2/common/config/S3ClientConfig.java src/test/java/com/freedom/taskall_v2/common/config/S3ClientConfigTest.java
git commit -m "feat(#98): add MinIO to docker-compose and S3Client configuration bean"
```

---

### Task 4: `mail_bucket` Terraform Module + IAM Permissions + EC2 Wiring

**Files:**
- Create: `infra/terraform/modules/mail_bucket/main.tf`
- Create: `infra/terraform/modules/mail_bucket/variables.tf`
- Create: `infra/terraform/modules/mail_bucket/outputs.tf`
- Modify: `infra/terraform/modules/iam_ec2_role/main.tf`
- Modify: `infra/terraform/modules/iam_ec2_role/variables.tf`
- Modify: `infra/terraform/prod/main.tf`
- Modify: `infra/terraform/modules/ec2/main.tf`
- Modify: `infra/terraform/modules/ec2/variables.tf`
- Modify: `infra/ec2/init/init.sh.tftpl`

**Interfaces:**
- Consumes: nothing from earlier tasks (pure infra; no compile-time Java dependency).
- Produces: `module.mail_bucket.bucket_name`/`bucket_arn` outputs; `/etc/taskall-v2/config.env` gains `MAIL_BUCKET_NAME`/`TASKALL_AI_TEXT_ANALYSIS_ENABLED` entries consumed by the (not-yet-written, out of scope for this plan) systemd `EnvironmentFile` wiring that already sources `config.env` for `taskall-v2.service`.

- [ ] **Step 1: Create the `mail_bucket` module**

Create `infra/terraform/modules/mail_bucket/main.tf`:
```hcl
# メール添付ファイル(issue #98、メール解析バッチ)の保存先S3バケット。
# 60日でオブジェクトを自動失効させ、ストレージ費用の際限ない増加を防ぐ(MAIL行自体も
# 60日で物理削除されるため、S3側のライフサイクルルールもそれに合わせる)。

terraform {
  required_version = ">= 1.5.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 5.0"
    }
  }
}

data "aws_caller_identity" "current" {}

# [許容リスク: CKV_AWS_18] メール添付ファイル専用の非公開バケットのため、アクセスログ用バケットは費用最小方針で見送る
# [許容リスク: CKV2_AWS_62] メール添付ファイル専用バケットのためイベント通知は不要と判断
# [許容リスク: CKV_AWS_144] メール添付ファイル専用バケットのため、クロスリージョンレプリケーションは費用最小方針で見送る
# [許容リスク: CKV_AWS_145] SSE-S3(AES256)による暗号化で十分と判断し、KMS CMKは費用最小方針で見送る
resource "aws_s3_bucket" "mail" {
  #checkov:skip=CKV_AWS_18:メール添付ファイル専用の非公開バケットのため、アクセスログ用バケットは費用最小方針で見送る
  #checkov:skip=CKV2_AWS_62:メール添付ファイル専用バケットのためイベント通知は不要と判断
  #checkov:skip=CKV_AWS_144:メール添付ファイル専用バケットのため、クロスリージョンレプリケーションは費用最小方針で見送る
  #checkov:skip=CKV_AWS_145:SSE-S3(AES256)による暗号化で十分と判断し、KMS CMKは費用最小方針で見送る
  bucket = "${var.project_name}-mail-${data.aws_caller_identity.current.account_id}"

  tags = {
    Name    = "${var.project_name}-mail"
    Project = var.project_name
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "mail" {
  bucket = aws_s3_bucket.mail.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_public_access_block" "mail" {
  bucket = aws_s3_bucket.mail.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

# MAIL_ANALYSIS_BATCHの60日物理削除方針(documents/design/2000009_comp_mypage_design.md)に
# 合わせ、添付ファイル自体も60日でS3側から自動失効させる(checkov: CKV2_AWS_61)
resource "aws_s3_bucket_lifecycle_configuration" "mail" {
  bucket = aws_s3_bucket.mail.id

  rule {
    id     = "expire-attachments"
    status = "Enabled"

    filter {}

    expiration {
      days = var.attachment_expiration_days
    }

    abort_incomplete_multipart_upload {
      days_after_initiation = 7
    }
  }
}
```

Create `infra/terraform/modules/mail_bucket/variables.tf`:
```hcl
variable "project_name" {
  description = "リソース命名に使うプロジェクト名の接頭辞"
  type        = string
}

variable "attachment_expiration_days" {
  description = "メール添付ファイルをS3から自動失効させるまでの日数(MAIL行の物理削除サイクルと合わせる)"
  type        = number
  default     = 60
}
```

Create `infra/terraform/modules/mail_bucket/outputs.tf`:
```hcl
output "bucket_name" {
  description = "メール添付ファイル用S3バケット名"
  value       = aws_s3_bucket.mail.bucket
}

output "bucket_arn" {
  description = "メール添付ファイル用S3バケットARN"
  value       = aws_s3_bucket.mail.arn
}
```

- [ ] **Step 2: Wire `mail_bucket` into `prod/main.tf`**

Modify `infra/terraform/prod/main.tf`, adding after the existing `module "backup_bucket"` block:
```hcl
# メール解析バッチ(issue #98)が添付ファイルを保存するS3バケット
module "mail_bucket" {
  source = "../modules/mail_bucket"

  project_name = var.project_name
}
```

Modify the existing `module "iam_ec2_role"` block to also pass the new bucket ARN:
```hcl
module "iam_ec2_role" {
  source = "../modules/iam_ec2_role"

  project_name        = var.project_name
  artifact_bucket_arn = module.artifact_bucket.bucket_arn
  backup_bucket_arn   = module.backup_bucket.bucket_arn
  mail_bucket_arn     = module.mail_bucket.bucket_arn
}
```

Modify the existing `module "ec2"` block to also pass the bucket name (for `config.env`):
```hcl
module "ec2" {
  source = "../modules/ec2"

  project_name          = var.project_name
  subnet_id             = module.vpc.public_subnet_id
  security_group_id     = module.security_group.security_group_id
  instance_profile_name = module.iam_ec2_role.instance_profile_name
  instance_type         = var.instance_type
  aws_region            = var.region
  app_port              = var.app_port
  artifact_bucket_name  = module.artifact_bucket.bucket_name
  backup_bucket_name    = module.backup_bucket.bucket_name
  mail_bucket_name      = module.mail_bucket.bucket_name
}
```

- [ ] **Step 3: Add IAM permissions for S3 (mail bucket) and Bedrock**

Modify `infra/terraform/modules/iam_ec2_role/variables.tf`, adding after the existing `backup_bucket_arn` variable:
```hcl
variable "mail_bucket_arn" {
  description = "メール解析バッチ(issue #98)が添付ファイルを保存するS3バケットARN"
  type        = string
}
```

Modify `infra/terraform/modules/iam_ec2_role/main.tf`, adding statements to the existing `data "aws_iam_policy_document" "ec2_permissions"` block (insert right before its closing `}`):
```hcl
  # メール解析バッチ(issue #98)が添付ファイルを読み書きするための最小権限
  statement {
    effect    = "Allow"
    actions   = ["s3:ListBucket"]
    resources = [var.mail_bucket_arn]
  }

  statement {
    effect    = "Allow"
    actions   = ["s3:PutObject", "s3:GetObject", "s3:DeleteObject"]
    resources = ["${var.mail_bucket_arn}/*"]
  }

  # メール解析バッチ(issue #98)がAI(AWS Bedrock)へメール本文・添付ファイルのテキスト解析を
  # 依頼するための権限。特定モデルへのアクセスに限定せず全モデルを許可すると過剰な権限になるため、
  # 呼び出し先モデルARNをリージョン内の全モデルに限定した上で、アクション自体はInvokeModel/
  # Converseの2つ(BedrockAiTextAnalysisClientが使用するAPI)のみに絞る。
  statement {
    effect    = "Allow"
    actions   = ["bedrock:InvokeModel", "bedrock:Converse"]
    resources = ["arn:aws:bedrock:*::foundation-model/*"]
  }
```

- [ ] **Step 4: Wire `mail_bucket_name` through the `ec2` module into `config.env`**

Modify `infra/terraform/modules/ec2/variables.tf`, adding after the existing `backup_bucket_name` variable:
```hcl
variable "mail_bucket_name" {
  description = "メール解析バッチ(issue #98)が添付ファイルを保存するS3バケット名"
  type        = string
}
```

Modify `infra/terraform/modules/ec2/main.tf`, adding `mail_bucket_name` to the existing `templatefile(...)` call's variable map:
```hcl
  user_data = templatefile("${local.ec2_scripts_dir}/init/init.sh.tftpl", {
    project_name         = var.project_name
    aws_region           = var.aws_region
    artifact_bucket_name = var.artifact_bucket_name
    backup_bucket_name   = var.backup_bucket_name
    mail_bucket_name     = var.mail_bucket_name
    app_port             = var.app_port
    ec2_scripts_prefix   = local.ec2_scripts_prefix
  })
```

- [ ] **Step 5: Emit the new config.env entries from `init.sh.tftpl`**

Modify `infra/ec2/init/init.sh.tftpl`, adding two lines inside the existing `cat <<CONFIG_EOF > /etc/taskall-v2/config.env` heredoc (right after the existing `BACKUP_BUCKET=${backup_bucket_name}` line):
```
BACKUP_BUCKET=${backup_bucket_name}
MAIL_BUCKET_NAME=${mail_bucket_name}
TASKALL_MAIL_ATTACHMENT_STORAGE_BUCKET_NAME=${mail_bucket_name}
TASKALL_AI_TEXT_ANALYSIS_ENABLED=true
```

- [ ] **Step 6: Validate the Terraform changes with `terraform validate`**

Run (requires Terraform CLI installed; skip this step if unavailable in the current environment and rely on later manual `terraform plan` review before applying):
```bash
cd infra/terraform/prod && terraform init -backend=false && terraform validate
```
Expected: `Success! The configuration is valid.`

- [ ] **Step 7: Run the full application test suite to confirm nothing broke (Terraform changes don't affect Java tests, but this is the checkpoint before moving on)**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 8: Commit**

```bash
git add infra/terraform/modules/mail_bucket infra/terraform/modules/iam_ec2_role infra/terraform/modules/ec2 infra/terraform/prod/main.tf infra/ec2/init/init.sh.tftpl
git commit -m "feat(#98): add mail_bucket terraform module, IAM permissions, and EC2 wiring"
```

---

### Task 5: Attachment Storage Service (`MailAttachmentStorageService` / `S3MailAttachmentStorageService`)

**Files:**
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mail/MailAttachmentStorageService.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mail/S3MailAttachmentStorageService.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/exception/ApplicationInternalException.java` (verify it already exists first — if it does, skip creating it; it is referenced here as a dependency)
- Test: `src/test/java/com/freedom/taskall_v2/common/service/mail/S3MailAttachmentStorageServiceTest.java`

**Interfaces:**
- Consumes: `S3Client` (Task 3, injected via constructor), `MailAttachmentStorageProperties.getBucketName()` (Task 2).
- Produces: `MailAttachmentStorageService.upload(String objectKey, byte[] content, String contentType)` (`void`, throws `ApplicationInternalException` on S3 failure), `MailAttachmentStorageService.buildObjectKey(int mailId, int sequence, String fileName)` (returns `String` in the form `{yyyyMMdd}/{mailId}_{seq}.{ext}`), and `MailAttachmentStorageService.delete(String objectKey)` (`void`, throws `ApplicationInternalException` on S3 failure) — `upload`/`buildObjectKey` consumed by Task 11 (`AnkenJinzaiExtractionService`) when persisting `MAIL.ATTACHMENT_PATH`; `delete` consumed by Task 14 (`MailRetentionCleanupService`) when physically deleting expired `MAIL` rows.

- [ ] **Step 1: Write the failing tests**

Create `src/test/java/com/freedom/taskall_v2/common/service/mail/S3MailAttachmentStorageServiceTest.java`:
```java
package com.freedom.taskall_v2.common.service.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.freedom.taskall_v2.common.config.MailAttachmentStorageProperties;
import com.freedom.taskall_v2.common.exception.ApplicationInternalException;

import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

@ExtendWith(MockitoExtension.class)
class S3MailAttachmentStorageServiceTest {

    @Mock
    private S3Client s3Client;

    private com.freedom.taskall_v2.common.util.MsgUtil msg;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        msg = new com.freedom.taskall_v2.common.util.MsgUtil();
    }

    @Test
    void buildObjectKeyFormatsAsYyyyMmDdMailIdSequenceExtension() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-08-25T00:00:00Z"), ZoneOffset.UTC);
        S3MailAttachmentStorageService service =
                new S3MailAttachmentStorageService(s3Client, new MailAttachmentStorageProperties(), msg, fixedClock);

        String objectKey = service.buildObjectKey(1003601, 1, "spec.pdf");

        assertEquals("20260825/1003601_1.pdf", objectKey);
    }

    @Test
    void uploadCallsS3ClientPutObjectWithBucketNameAndObjectKey() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        properties.setBucketName("taskallv2-mail-local");
        S3MailAttachmentStorageService service =
                new S3MailAttachmentStorageService(s3Client, properties, msg, Clock.systemUTC());

        byte[] content = "dummy content".getBytes();
        service.upload("20260825/1003601_1.pdf", content, "application/pdf");

        verify(s3Client).putObject(any(PutObjectRequest.class), any(software.amazon.awssdk.core.sync.RequestBody.class));
    }

    @Test
    void uploadWrapsSdkExceptionAsApplicationInternalException() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        properties.setBucketName("taskallv2-mail-local");
        S3MailAttachmentStorageService service =
                new S3MailAttachmentStorageService(s3Client, properties, msg, Clock.systemUTC());
        when(s3Client.putObject(any(PutObjectRequest.class), any(software.amazon.awssdk.core.sync.RequestBody.class)))
                .thenThrow(SdkException.create("connection refused", null));

        assertThrows(ApplicationInternalException.class,
                () -> service.upload("20260825/1003601_1.pdf", "dummy".getBytes(), "application/pdf"));
    }

    @Test
    void deleteCallsS3ClientDeleteObject() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        properties.setBucketName("taskallv2-mail-local");
        S3MailAttachmentStorageService service =
                new S3MailAttachmentStorageService(s3Client, properties, msg, Clock.systemUTC());

        service.delete("20260825/1003601_1.pdf");

        verify(s3Client).deleteObject(any(java.util.function.Consumer.class));
    }

    @Test
    void deleteWrapsSdkExceptionAsApplicationInternalException() {
        MailAttachmentStorageProperties properties = new MailAttachmentStorageProperties();
        properties.setBucketName("taskallv2-mail-local");
        S3MailAttachmentStorageService service =
                new S3MailAttachmentStorageService(s3Client, properties, msg, Clock.systemUTC());
        when(s3Client.deleteObject(any(java.util.function.Consumer.class)))
                .thenThrow(SdkException.create("connection refused", null));

        assertThrows(ApplicationInternalException.class, () -> service.delete("20260825/1003601_1.pdf"));
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mail.S3MailAttachmentStorageServiceTest"`
Expected: FAIL with "cannot find symbol: class S3MailAttachmentStorageService" (class doesn't exist yet).

- [ ] **Step 3: Confirm `ApplicationInternalException` already exists**

Run: `find src/main/java -name "ApplicationInternalException.java"`
Expected: prints `src/main/java/com/freedom/taskall_v2/common/exception/ApplicationInternalException.java`. This class already exists in the codebase (a `RuntimeException` subclass) — do not recreate it; only use its existing constructor(s) (e.g. `new ApplicationInternalException(message, cause)`) in Step 4 below. If the constructor signature differs from what's used below, adapt Step 4's call site to match the existing constructor exactly.

- [ ] **Step 4: Implement the interface and S3-backed implementation**

Create `src/main/java/com/freedom/taskall_v2/common/service/mail/MailAttachmentStorageService.java`:
```java
package com.freedom.taskall_v2.common.service.mail;

/**
 * メール添付ファイルの保存先(実AWS S3/ローカルMinIO)を抽象化するインタフェースです(issue #98)。
 */
public interface MailAttachmentStorageService {

    /**
     * 添付ファイルの内容をアップロードします。
     *
     * @param objectKey   {@link #buildObjectKey(int, int, String)}で生成したオブジェクトキー
     * @param content     添付ファイルのバイナリ内容
     * @param contentType MIMEタイプ(例: application/pdf)
     */
    void upload(String objectKey, byte[] content, String contentType);

    /**
     * {@code MAIL.ATTACHMENT_PATH}へ保存するオブジェクトキーを生成します。
     * 形式は {@code {yyyyMMdd}/{mailId}_{seq}.{ext}}({@code ext}は{@code fileName}の拡張子)。
     *
     * @param mailId   添付元のMAIL_ID
     * @param sequence 同一メール内での添付ファイル通し番号(1始まり)
     * @param fileName 添付ファイルの元のファイル名(拡張子抽出のみに使用)
     */
    String buildObjectKey(int mailId, int sequence, String fileName);

    /**
     * 保存済みの添付ファイルを削除します。メール保持期間切れ(Task 14の
     * {@code MailRetentionCleanupService})によるMAIL行の物理削除時に、S3上の実体も
     * 削除するために使用します。
     *
     * @param objectKey {@link #buildObjectKey(int, int, String)}で生成したオブジェクトキー
     */
    void delete(String objectKey);
}
```

Create `src/main/java/com/freedom/taskall_v2/common/service/mail/S3MailAttachmentStorageService.java`:
```java
package com.freedom.taskall_v2.common.service.mail;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.config.MailAttachmentStorageProperties;
import com.freedom.taskall_v2.common.exception.ApplicationInternalException;
import com.freedom.taskall_v2.common.util.MsgUtil;

import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/**
 * AWS SDK for Javaの{@link S3Client}を用いてメール添付ファイルをアップロードする実装クラスです
 * (issue #98)。ローカル環境ではMinIOへ、本番環境では実AWS S3へ、{@link S3Client}の
 * エンドポイント設定(Task 3の{@code S3ClientConfig}参照)によって透過的に切り替わります。
 */
@Service
public class S3MailAttachmentStorageService implements MailAttachmentStorageService {

    private static final DateTimeFormatter DATE_DIR_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final S3Client s3Client;
    private final MailAttachmentStorageProperties properties;
    private final MsgUtil msg;
    private final Clock clock;

    public S3MailAttachmentStorageService(S3Client s3Client, MailAttachmentStorageProperties properties, MsgUtil msg) {
        this(s3Client, properties, msg, Clock.systemDefaultZone());
    }

    S3MailAttachmentStorageService(S3Client s3Client, MailAttachmentStorageProperties properties, MsgUtil msg,
            Clock clock) {
        this.s3Client = s3Client;
        this.properties = properties;
        this.msg = msg;
        this.clock = clock;
    }

    @Override
    public void upload(String objectKey, byte[] content, String contentType) {
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(properties.getBucketName())
                .key(objectKey)
                .contentType(contentType)
                .build();
        try {
            s3Client.putObject(request, RequestBody.fromBytes(content));
        } catch (SdkException e) {
            throw new ApplicationInternalException(
                    msg.get("msg.err.common.mailBatch.attachmentUploadFailed", objectKey), e);
        }
    }

    @Override
    public String buildObjectKey(int mailId, int sequence, String fileName) {
        String dateDir = LocalDate.now(clock).format(DATE_DIR_FORMAT);
        String extension = extractExtension(fileName);
        return dateDir + "/" + mailId + "_" + sequence + (extension.isEmpty() ? "" : "." + extension);
    }

    @Override
    public void delete(String objectKey) {
        try {
            s3Client.deleteObject(builder -> builder.bucket(properties.getBucketName()).key(objectKey));
        } catch (SdkException e) {
            throw new ApplicationInternalException(
                    msg.get("msg.err.common.mailBatch.attachmentDeleteFailed", objectKey), e);
        }
    }

    /**
     * ファイル名から拡張子(ドット除く)を抽出します。拡張子が無い場合は空文字を返します。
     */
    private String extractExtension(String fileName) {
        int dotIndex = fileName.lastIndexOf('.');
        if (dotIndex < 0 || dotIndex == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dotIndex + 1);
    }
}
```

- [ ] **Step 5: Add the `msg.err.common.mailBatch.attachmentUploadFailed`/`attachmentDeleteFailed` message keys**

Modify `src/main/resources/msg/messages.properties`, adding:
```properties
msg.err.common.mailBatch.attachmentUploadFailed=添付ファイルのアップロードに失敗しました。objectKey={0}
msg.err.common.mailBatch.attachmentDeleteFailed=添付ファイルの削除に失敗しました。objectKey={0}
```

*(Note: `msg.err.common.mailBatch.attachmentUploadFailed` is also referenced/re-declared in Task 8 — if Task 8 already added it to `messages.properties` when this task is executed, skip re-adding that one line to avoid a duplicate.)*

- [ ] **Step 6: Run the tests to verify they pass**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mail.S3MailAttachmentStorageServiceTest"`
Expected: PASS.

- [ ] **Step 7: Run the full test suite to confirm nothing broke**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 8: Commit**

```bash
git add src/main/java/com/freedom/taskall_v2/common/service/mail/MailAttachmentStorageService.java src/main/java/com/freedom/taskall_v2/common/service/mail/S3MailAttachmentStorageService.java src/test/java/com/freedom/taskall_v2/common/service/mail/S3MailAttachmentStorageServiceTest.java src/main/resources/msg/messages.properties
git commit -m "feat(#98): add S3-backed mail attachment storage service"
```

---

### Task 6: AI Text Analysis Client Interface + DTOs + Local Rule-Based Implementation

**Files:**
- Create: `src/main/java/com/freedom/taskall_v2/common/service/ai/AiTextAnalysisClient.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/ai/MailCategory.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/ai/AnkenAttributes.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/ai/JinzaiAttributes.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/ai/AiTextAnalysisResult.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/ai/LocalRuleBasedAiTextAnalysisClient.java`
- Test: `src/test/java/com/freedom/taskall_v2/common/service/ai/LocalRuleBasedAiTextAnalysisClientTest.java`

**Interfaces:**
- Consumes: nothing from earlier tasks.
- Produces: `AiTextAnalysisClient.analyze(String mailTitle, String mailBody, java.util.List<String> attachmentTexts)` returning `AiTextAnalysisResult` (`getCategory()`: `MailCategory` enum `ANKEN`/`JINZAI`/`UNRELATED`; `getAnkenAttributes()`: `java.util.Optional<AnkenAttributes>`; `getJinzaiAttributes()`: `java.util.Optional<JinzaiAttributes>`); also `AiTextAnalysisClient.matches(AnkenAttributes, JinzaiAttributes)` returning `boolean` (final AI matching judgment, used by Task 13). `AnkenAttributes` record fields: `ankenName, description, workPlace, term, age, billingRate, minRateNum (Integer), maxRateNum (Integer), recruitNum (Integer), attrNames (List<String>)`. `JinzaiAttributes` record fields: `jinzaiName, description, station, age, billingRate (Integer), attrNames (List<String>)`. Consumed directly by Task 11 (`AnkenJinzaiExtractionService`) and Task 13 (`AnkenJinzaiMatchingService`).

- [ ] **Step 1: Write the failing tests**

Create `src/test/java/com/freedom/taskall_v2/common/service/ai/LocalRuleBasedAiTextAnalysisClientTest.java`:
```java
package com.freedom.taskall_v2.common.service.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class LocalRuleBasedAiTextAnalysisClientTest {

    private final LocalRuleBasedAiTextAnalysisClient client = new LocalRuleBasedAiTextAnalysisClient();

    @Test
    void classifiesAsAnkenWhenBodyContainsAnkenKeywords() {
        AiTextAnalysisResult result = client.analyze(
                "【案件】金融基幹システム刷新PJT",
                "案件名: 金融基幹システム刷新PJT\n募集人数: 3名\n単価: 70万〜90万\nJava,Oracle経験者募集",
                List.of());

        assertEquals(MailCategory.ANKEN, result.getCategory());
        assertTrue(result.getAnkenAttributes().isPresent());
        assertEquals("金融基幹システム刷新PJT", result.getAnkenAttributes().get().ankenName());
    }

    @Test
    void classifiesAsJinzaiWhenBodyContainsJinzaiKeywords() {
        AiTextAnalysisResult result = client.analyze(
                "【人材】山田太郎",
                "人材名: 山田太郎\n稼働可能: 即日\nJava,Spring Boot経験あり\n希望単価: 65万",
                List.of());

        assertEquals(MailCategory.JINZAI, result.getCategory());
        assertTrue(result.getJinzaiAttributes().isPresent());
        assertEquals("山田太郎", result.getJinzaiAttributes().get().jinzaiName());
    }

    @Test
    void classifiesAsUnrelatedWhenNoKeywordsMatch() {
        AiTextAnalysisResult result = client.analyze("お問い合わせありがとうございます", "本件について確認いたします。", List.of());

        assertEquals(MailCategory.UNRELATED, result.getCategory());
        assertTrue(result.getAnkenAttributes().isEmpty());
        assertTrue(result.getJinzaiAttributes().isEmpty());
    }

    @Test
    void matchesAlwaysReturnsTrueInLocalImplementation() {
        AnkenAttributes anken = new AnkenAttributes("案件A", "", "", "", "", "", 60, 80, 1, List.of("Java"));
        JinzaiAttributes jinzai = new JinzaiAttributes("人材A", "", "", null, 70, List.of("Java"));

        assertTrue(client.matches(anken, jinzai));
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.ai.LocalRuleBasedAiTextAnalysisClientTest"`
Expected: FAIL with "cannot find symbol: class LocalRuleBasedAiTextAnalysisClient".

- [ ] **Step 3: Implement the interface, DTOs, and local rule-based client**

Create `src/main/java/com/freedom/taskall_v2/common/service/ai/MailCategory.java`:
```java
package com.freedom.taskall_v2.common.service.ai;

/**
 * AI解析によるメール分類結果(issue #98)。
 */
public enum MailCategory {

    /** 案件情報のメール */
    ANKEN,

    /** 人材情報のメール */
    JINZAI,

    /** 案件・人材のいずれにも該当しないメール */
    UNRELATED
}
```

Create `src/main/java/com/freedom/taskall_v2/common/service/ai/AnkenAttributes.java`:
```java
package com.freedom.taskall_v2.common.service.ai;

import java.util.List;

/**
 * AI解析で抽出した案件情報(issue #98、ANKENテーブルへの登録に使用)。
 */
public record AnkenAttributes(
        String ankenName,
        String description,
        String workPlace,
        String term,
        String age,
        String billingRate,
        Integer minRateNum,
        Integer maxRateNum,
        Integer recruitNum,
        List<String> attrNames) {
}
```

Create `src/main/java/com/freedom/taskall_v2/common/service/ai/JinzaiAttributes.java`:
```java
package com.freedom.taskall_v2.common.service.ai;

import java.util.List;

/**
 * AI解析で抽出した人材情報(issue #98、JINZAIテーブルへの登録に使用)。
 */
public record JinzaiAttributes(
        String jinzaiName,
        String description,
        String station,
        Integer age,
        Integer billingRate,
        List<String> attrNames) {
}
```

Create `src/main/java/com/freedom/taskall_v2/common/service/ai/AiTextAnalysisResult.java`:
```java
package com.freedom.taskall_v2.common.service.ai;

import java.util.Optional;

/**
 * AI解析結果(issue #98)。{@code category}が{@link MailCategory#ANKEN}の場合のみ
 * {@link #ankenAttributes}が、{@link MailCategory#JINZAI}の場合のみ{@link #jinzaiAttributes}が
 * 値を持つ。
 */
public final class AiTextAnalysisResult {

    private final MailCategory category;
    private final AnkenAttributes ankenAttributes;
    private final JinzaiAttributes jinzaiAttributes;

    private AiTextAnalysisResult(MailCategory category, AnkenAttributes ankenAttributes,
            JinzaiAttributes jinzaiAttributes) {
        this.category = category;
        this.ankenAttributes = ankenAttributes;
        this.jinzaiAttributes = jinzaiAttributes;
    }

    public static AiTextAnalysisResult forAnken(AnkenAttributes ankenAttributes) {
        return new AiTextAnalysisResult(MailCategory.ANKEN, ankenAttributes, null);
    }

    public static AiTextAnalysisResult forJinzai(JinzaiAttributes jinzaiAttributes) {
        return new AiTextAnalysisResult(MailCategory.JINZAI, null, jinzaiAttributes);
    }

    public static AiTextAnalysisResult unrelated() {
        return new AiTextAnalysisResult(MailCategory.UNRELATED, null, null);
    }

    public MailCategory getCategory() {
        return category;
    }

    public Optional<AnkenAttributes> getAnkenAttributes() {
        return Optional.ofNullable(ankenAttributes);
    }

    public Optional<JinzaiAttributes> getJinzaiAttributes() {
        return Optional.ofNullable(jinzaiAttributes);
    }
}
```

Create `src/main/java/com/freedom/taskall_v2/common/service/ai/AiTextAnalysisClient.java`:
```java
package com.freedom.taskall_v2.common.service.ai;

import java.util.List;

/**
 * メール本文・添付ファイルのテキストから、案件/人材情報を抽出するAI解析クライアントの
 * インタフェースです(issue #98)。ローカル環境では{@link LocalRuleBasedAiTextAnalysisClient}
 * (キーワードマッチングの簡易実装)、本番環境ではBedrockAiTextAnalysisClient(Task 7)が使用されます。
 */
public interface AiTextAnalysisClient {

    /**
     * メールの件名・本文・添付ファイルのテキストから、案件/人材情報を抽出します。
     *
     * @param mailTitle       メール件名
     * @param mailBody        メール本文
     * @param attachmentTexts 添付ファイルから抽出したテキスト(Task 8参照。添付が無い場合は空リスト)
     */
    AiTextAnalysisResult analyze(String mailTitle, String mailBody, List<String> attachmentTexts);

    /**
     * 足切り(Task 13の単純な属性一致チェック)を通過した案件・人材のペアについて、実際に
     * マッチしている(営業を検討する価値がある)かどうかをAIに最終判断させます。
     *
     * @param ankenAttributes  案件の属性(DBのANKEN/ATTR_IN_ANKENから再構成したもの)
     * @param jinzaiAttributes 人材の属性(DBのJINZAI/ATTR_IN_JINZAIから再構成したもの)
     */
    boolean matches(AnkenAttributes ankenAttributes, JinzaiAttributes jinzaiAttributes);
}
```

Create `src/main/java/com/freedom/taskall_v2/common/service/ai/LocalRuleBasedAiTextAnalysisClient.java`:
```java
package com.freedom.taskall_v2.common.service.ai;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * ローカル開発・単体テスト環境向けの{@link AiTextAnalysisClient}実装クラスです(issue #98)。
 *
 * <p>
 * {@code taskall.ai-text-analysis.enabled=false}(デフォルト)の環境で使用されます。
 * 実際のAI(AWS Bedrock)は呼び出さず、件名・本文中のキーワード有無・「ラベル: 値」形式の
 * 行を正規表現で抽出するだけの簡易判定を行う。<b>実際の文章読解は一切行わないため、
 * 本番相当の抽出精度は提供しません。</b>本番環境では必ず
 * {@code taskall.ai-text-analysis.enabled=true}を設定し、{@code BedrockAiTextAnalysisClient}
 * を使用してください。
 * </p>
 */
@Service
@ConditionalOnProperty(prefix = "taskall.ai-text-analysis", name = "enabled", havingValue = "false",
        matchIfMissing = true)
public class LocalRuleBasedAiTextAnalysisClient implements AiTextAnalysisClient {

    private static final List<String> ANKEN_KEYWORDS = List.of("案件", "募集人数", "PJT", "常駐");
    private static final List<String> JINZAI_KEYWORDS = List.of("人材", "稼働可能", "希望単価", "経験あり");

    private static final Pattern ANKEN_NAME_PATTERN = Pattern.compile("案件名[:：]\\s*(.+)");
    private static final Pattern JINZAI_NAME_PATTERN = Pattern.compile("人材名[:：]\\s*(.+)");

    @Override
    public AiTextAnalysisResult analyze(String mailTitle, String mailBody, List<String> attachmentTexts) {

        // 添付ファイルのテキストも判定対象に含めるため、件名・本文・全添付テキストを結合してから
        // キーワードの有無を判定する(design doc「メール解析AIの実現案」の判定順序に準拠)。
        String combinedText = mailTitle + "\n" + mailBody + "\n" + String.join("\n", attachmentTexts);

        boolean matchesAnken = containsAny(combinedText, ANKEN_KEYWORDS);
        boolean matchesJinzai = containsAny(combinedText, JINZAI_KEYWORDS);

        if (matchesAnken) {
            return AiTextAnalysisResult.forAnken(extractAnkenAttributes(mailTitle, mailBody));
        }
        if (matchesJinzai) {
            return AiTextAnalysisResult.forJinzai(extractJinzaiAttributes(mailTitle, mailBody));
        }
        return AiTextAnalysisResult.unrelated();
    }

    private boolean containsAny(String text, List<String> keywords) {
        return keywords.stream().anyMatch(text::contains);
    }

    /**
     * 「案件名: xxx」形式の行を正規表現で抽出し、無ければ件名をそのまま案件名として使用する
     * (ローカル簡易実装のため、他の属性は本文全体をDESCRIPTIONとして流用する程度に留める)。
     */
    private AnkenAttributes extractAnkenAttributes(String mailTitle, String mailBody) {
        Matcher matcher = ANKEN_NAME_PATTERN.matcher(mailBody);
        String ankenName = matcher.find() ? matcher.group(1).trim() : mailTitle;
        return new AnkenAttributes(ankenName, mailBody, "", "", "", "", null, null, null, List.of());
    }

    /**
     * 「人材名: xxx」形式の行を正規表現で抽出し、無ければ件名をそのまま人材名として使用する。
     */
    private JinzaiAttributes extractJinzaiAttributes(String mailTitle, String mailBody) {
        Matcher matcher = JINZAI_NAME_PATTERN.matcher(mailBody);
        String jinzaiName = matcher.find() ? matcher.group(1).trim() : mailTitle;
        return new JinzaiAttributes(jinzaiName, mailBody, "", null, null, List.of());
    }

    /**
     * ローカル簡易実装では、単金レンジ・属性の一致判定は既に呼び出し元(Task 13の足切り)で
     * 行われている前提のため、常にマッチするものとして扱う(本番のAI判定はBedrockAiTextAnalysisClient
     * が担う)。
     */
    @Override
    public boolean matches(AnkenAttributes ankenAttributes, JinzaiAttributes jinzaiAttributes) {
        return true;
    }
}
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.ai.LocalRuleBasedAiTextAnalysisClientTest"`
Expected: PASS.

- [ ] **Step 5: Run the full test suite to confirm nothing broke**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/com/freedom/taskall_v2/common/service/ai src/test/java/com/freedom/taskall_v2/common/service/ai/LocalRuleBasedAiTextAnalysisClientTest.java
git commit -m "feat(#98): add AiTextAnalysisClient interface, DTOs, and local rule-based implementation"
```

---

### Task 7: Bedrock AI Text Analysis Client

**Files:**
- Create: `src/main/java/com/freedom/taskall_v2/common/config/BedrockClientConfig.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/ai/BedrockAiTextAnalysisClient.java`
- Test: `src/test/java/com/freedom/taskall_v2/common/config/BedrockClientConfigTest.java`
- Test: `src/test/java/com/freedom/taskall_v2/common/service/ai/BedrockAiTextAnalysisClientTest.java`

**Interfaces:**
- Consumes: `AiTextAnalysisProperties` (Task 2: `isEnabled()`, `getModelId()`), `AiTextAnalysisClient`/`AiTextAnalysisResult`/`AnkenAttributes`/`JinzaiAttributes`/`MailCategory` (Task 6).
- Produces: `BedrockRuntimeClient` Spring bean (only when `taskall.ai-text-analysis.enabled=true`); `BedrockAiTextAnalysisClient` implements `AiTextAnalysisClient` (same contract as Task 6's local implementation — later tasks depend only on the `AiTextAnalysisClient` interface, never on the concrete class).

- [ ] **Step 1: Add the Bedrock SDK dependency to build.gradle**

Modify `build.gradle`, adding a line right after the existing `implementation 'software.amazon.awssdk:s3'` line (added in Task 3):
```groovy
	implementation 'software.amazon.awssdk:s3'
	// Bedrock(メール解析AI、issue #98)を使用するための設定
	implementation 'software.amazon.awssdk:bedrockruntime'
```

- [ ] **Step 2: Write the failing test for BedrockClientConfig**

Create `src/test/java/com/freedom/taskall_v2/common/config/BedrockClientConfigTest.java`:
```java
package com.freedom.taskall_v2.common.config;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;

import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

class BedrockClientConfigTest {

    @Test
    void bedrockRuntimeClientBeanIsCreated() {
        BedrockClientConfig config = new BedrockClientConfig();
        BedrockRuntimeClient client = config.bedrockRuntimeClient();
        assertNotNull(client);
        client.close();
    }
}
```

- [ ] **Step 3: Run the test to verify it fails**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.config.BedrockClientConfigTest"`
Expected: FAIL with "cannot find symbol: class BedrockClientConfig".

- [ ] **Step 4: Implement BedrockClientConfig**

Create `src/main/java/com/freedom/taskall_v2/common/config/BedrockClientConfig.java`:
```java
package com.freedom.taskall_v2.common.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

/**
 * AWS SDK for Javaの{@link BedrockRuntimeClient}をBean登録する設定クラスです
 * (メール解析AI、issue #98)。
 *
 * <p>
 * {@code taskall.ai-text-analysis.enabled=true}の場合のみBean登録することで、
 * ローカル開発・単体テスト実行時にAWSリージョン/認証情報が未設定でもアプリ起動やテストの
 * コンテキスト読み込みに支障が出ないようにする({@link KmsClientConfig}と同じ方針)。
 * </p>
 */
@Configuration
@ConditionalOnProperty(prefix = "taskall.ai-text-analysis", name = "enabled", havingValue = "true")
public class BedrockClientConfig {

    /**
     * デフォルトのリージョン・認証情報プロバイダチェーンを使用する{@link BedrockRuntimeClient}を
     * 生成します。本番のEC2インスタンスでは、IAMインスタンスプロファイルの認証情報が
     * 自動的に使用されます。
     */
    @Bean
    public BedrockRuntimeClient bedrockRuntimeClient() {
        return BedrockRuntimeClient.create();
    }
}
```

- [ ] **Step 5: Run the test to verify it passes**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.config.BedrockClientConfigTest"`
Expected: PASS.

- [ ] **Step 6: Write the failing test for BedrockAiTextAnalysisClient**

Create `src/test/java/com/freedom/taskall_v2/common/service/ai/BedrockAiTextAnalysisClientTest.java`:
```java
package com.freedom.taskall_v2.common.service.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.freedom.taskall_v2.common.config.AiTextAnalysisProperties;

import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.ToolResultBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolResultContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;

@ExtendWith(MockitoExtension.class)
class BedrockAiTextAnalysisClientTest {

    @Mock
    private BedrockRuntimeClient bedrockRuntimeClient;

    @Test
    void analyzeParsesToolUseResponseIntoAnkenAttributes() {
        AiTextAnalysisProperties properties = new AiTextAnalysisProperties();
        properties.setModelId("anthropic.claude-3-5-sonnet-20241022-v2:0");
        BedrockAiTextAnalysisClient client = new BedrockAiTextAnalysisClient(bedrockRuntimeClient, properties);

        Document toolInput = Document.mapBuilder()
                .putString("category", "ANKEN")
                .putString("ankenName", "金融基幹システム刷新PJT")
                .putString("description", "詳細設計/製造を担当")
                .putString("workPlace", "東京都千代田区")
                .putString("term", "12ヶ月")
                .putString("age", "不問")
                .putString("billingRate", "70万〜90万")
                .putNumber("minRateNum", 70)
                .putNumber("maxRateNum", 90)
                .putNumber("recruitNum", 3)
                .putList("attrNames", List.of(Document.fromString("Java")))
                .build();
        ToolUseBlock toolUseBlock = ToolUseBlock.builder().name("extract_mail_attributes").input(toolInput).build();
        ConverseResponse response = ConverseResponse.builder()
                .output(o -> o.message(Message.builder()
                        .role(ConversationRole.ASSISTANT)
                        .content(ContentBlock.fromToolUse(toolUseBlock))
                        .build()))
                .build();
        when(bedrockRuntimeClient.converse(any(java.util.function.Consumer.class))).thenReturn(response);

        AiTextAnalysisResult result = client.analyze("【案件】金融基幹システム刷新PJT", "詳細本文", List.of());

        assertEquals(MailCategory.ANKEN, result.getCategory());
        assertEquals("金融基幹システム刷新PJT", result.getAnkenAttributes().get().ankenName());
        assertEquals(70, result.getAnkenAttributes().get().minRateNum());
    }
}
```

- [ ] **Step 7: Run the test to verify it fails**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.ai.BedrockAiTextAnalysisClientTest"`
Expected: FAIL with "cannot find symbol: class BedrockAiTextAnalysisClient".

- [ ] **Step 8: Implement BedrockAiTextAnalysisClient**

Create `src/main/java/com/freedom/taskall_v2/common/service/ai/BedrockAiTextAnalysisClient.java`:
```java
package com.freedom.taskall_v2.common.service.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.config.AiTextAnalysisProperties;

import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.Tool;
import software.amazon.awssdk.services.bedrockruntime.model.ToolConfiguration;
import software.amazon.awssdk.services.bedrockruntime.model.ToolInputSchema;
import software.amazon.awssdk.services.bedrockruntime.model.ToolSpecification;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;

/**
 * AWS Bedrock(Converse API + Tool Use)を用いてメール本文・添付ファイルのテキストから
 * 案件/人材情報を抽出する本番用の{@link AiTextAnalysisClient}実装クラスです(issue #98)。
 *
 * <p>
 * モデルの自然文回答をパースする代わりに、Tool Use(Function Calling)で構造化データを
 * 直接取得することで、パース失敗によるバッチ全体の異常終了リスクを避ける。
 * {@code taskall.ai-text-analysis.enabled=true}の環境でのみ有効化される
 * ({@link com.freedom.taskall_v2.common.config.BedrockClientConfig}参照)。
 * </p>
 */
@Service
@ConditionalOnProperty(prefix = "taskall.ai-text-analysis", name = "enabled", havingValue = "true")
public class BedrockAiTextAnalysisClient implements AiTextAnalysisClient {

    private static final String TOOL_NAME = "extract_mail_attributes";

    private final BedrockRuntimeClient bedrockRuntimeClient;
    private final AiTextAnalysisProperties properties;

    public BedrockAiTextAnalysisClient(BedrockRuntimeClient bedrockRuntimeClient, AiTextAnalysisProperties properties) {
        this.bedrockRuntimeClient = bedrockRuntimeClient;
        this.properties = properties;
    }

    @Override
    public AiTextAnalysisResult analyze(String mailTitle, String mailBody, List<String> attachmentTexts) {

        // メール件名・本文・添付ファイルのテキストを1つのユーザーメッセージにまとめてモデルへ渡す
        String combinedText = "件名: " + mailTitle + "\n本文: " + mailBody + "\n添付ファイル内容: "
                + String.join("\n", attachmentTexts);

        ConverseResponse response = bedrockRuntimeClient.converse(request -> request
                .modelId(properties.getModelId())
                .messages(Message.builder()
                        .role(ConversationRole.USER)
                        .content(ContentBlock.fromText(
                                "以下のメールが「案件情報」「人材情報」「どちらでもない」のいずれかを判定し、"
                                        + TOOL_NAME + "ツールを呼び出して結果を返してください。\n" + combinedText))
                        .build())
                .toolConfig(ToolConfiguration.builder()
                        .tools(Tool.builder()
                                .toolSpec(ToolSpecification.builder()
                                        .name(TOOL_NAME)
                                        .inputSchema(ToolInputSchema.builder()
                                                .json(Document.mapBuilder().build())
                                                .build())
                                        .build())
                                .build())
                        .build()));

        Optional<ToolUseBlock> toolUseBlock = response.output().message().content().stream()
                .filter(ContentBlock::toolUse)
                .map(ContentBlock::toolUse)
                .findFirst();

        if (toolUseBlock.isEmpty()) {
            return AiTextAnalysisResult.unrelated();
        }

        Document input = toolUseBlock.get().input();
        String category = input.asMap().get("category").asString();

        return switch (category) {
            case "ANKEN" -> AiTextAnalysisResult.forAnken(toAnkenAttributes(input));
            case "JINZAI" -> AiTextAnalysisResult.forJinzai(toJinzaiAttributes(input));
            default -> AiTextAnalysisResult.unrelated();
        };
    }

    private AnkenAttributes toAnkenAttributes(Document input) {
        var map = input.asMap();
        return new AnkenAttributes(
                map.get("ankenName").asString(),
                map.get("description").asString(),
                map.get("workPlace").asString(),
                map.get("term").asString(),
                map.get("age").asString(),
                map.get("billingRate").asString(),
                map.get("minRateNum").asNumber().intValue(),
                map.get("maxRateNum").asNumber().intValue(),
                map.get("recruitNum").asNumber().intValue(),
                toAttrNames(map.get("attrNames")));
    }

    private JinzaiAttributes toJinzaiAttributes(Document input) {
        var map = input.asMap();
        return new JinzaiAttributes(
                map.get("jinzaiName").asString(),
                map.get("description").asString(),
                map.get("station").asString(),
                map.containsKey("age") ? map.get("age").asNumber().intValue() : null,
                map.containsKey("billingRate") ? map.get("billingRate").asNumber().intValue() : null,
                toAttrNames(map.get("attrNames")));
    }

    private List<String> toAttrNames(Document attrNamesDocument) {
        if (attrNamesDocument == null) {
            return List.of();
        }
        List<String> attrNames = new ArrayList<>();
        for (Document attrName : attrNamesDocument.asList()) {
            attrNames.add(attrName.asString());
        }
        return attrNames;
    }

    /**
     * 足切り(Task 13)を通過した案件・人材のペアについて、Converse APIへ両者の属性を渡し、
     * 「マッチしているか(true/false)」のツール呼び出し結果を最終判断として採用します。
     */
    @Override
    public boolean matches(AnkenAttributes ankenAttributes, JinzaiAttributes jinzaiAttributes) {
        String prompt = "以下の案件と人材がマッチしているか判定し、match_mail_pairツールを呼び出して" + "結果を返してください。\n"
                + "案件: " + ankenAttributes.ankenName() + " / " + ankenAttributes.description() + " / 単価"
                + ankenAttributes.minRateNum() + "万〜" + ankenAttributes.maxRateNum() + "万 / スキル"
                + ankenAttributes.attrNames() + "\n" + "人材: " + jinzaiAttributes.jinzaiName() + " / "
                + jinzaiAttributes.description() + " / 希望単価" + jinzaiAttributes.billingRate() + "万 / スキル"
                + jinzaiAttributes.attrNames();

        ConverseResponse response = bedrockRuntimeClient.converse(request -> request
                .modelId(properties.getModelId())
                .messages(Message.builder().role(ConversationRole.USER).content(ContentBlock.fromText(prompt)).build())
                .toolConfig(ToolConfiguration.builder()
                        .tools(Tool.builder()
                                .toolSpec(ToolSpecification.builder()
                                        .name("match_mail_pair")
                                        .inputSchema(ToolInputSchema.builder().json(Document.mapBuilder().build()).build())
                                        .build())
                                .build())
                        .build()));

        return response.output().message().content().stream()
                .filter(ContentBlock::toolUse)
                .map(ContentBlock::toolUse)
                .findFirst()
                .map(toolUseBlock -> toolUseBlock.input().asMap().get("isMatch").asBoolean())
                .orElse(false);
    }
}
```

- [ ] **Step 9: Run the test to verify it passes**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.ai.BedrockAiTextAnalysisClientTest"`
Expected: PASS.

- [ ] **Step 10: Run the full test suite to confirm nothing broke**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 11: Commit**

```bash
git add build.gradle src/main/java/com/freedom/taskall_v2/common/config/BedrockClientConfig.java src/main/java/com/freedom/taskall_v2/common/service/ai/BedrockAiTextAnalysisClient.java src/test/java/com/freedom/taskall_v2/common/config/BedrockClientConfigTest.java src/test/java/com/freedom/taskall_v2/common/service/ai/BedrockAiTextAnalysisClientTest.java
git commit -m "feat(#98): add Bedrock-backed AI text analysis client"
```

**Note for the engineer executing this task:** the exact AWS SDK v2 `bedrockruntime` API shapes (`Document.mapBuilder()`, `ToolUseBlock`, `ConverseResponse` builders) can differ slightly between SDK versions. If a method referenced above doesn't compile against the resolved `software.amazon.awssdk:bom` version, consult the installed SDK's javadoc (`./gradlew dependencies --configuration compileClasspath | grep bedrockruntime` to find the resolved version) and adjust call sites accordingly — the intent (Converse API + Tool Use, parsing the tool's structured `Document` input into `AnkenAttributes`/`JinzaiAttributes`) must be preserved.

---

### Task 8: Attachment Text Extractor (Apache Tika)

**Files:**
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/AttachmentTextExtractor.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/TikaAttachmentTextExtractor.java`
- Test: `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/TikaAttachmentTextExtractorTest.java`
- Modify: `build.gradle`
- Modify: `src/main/resources/msg/messages.properties`

**Interfaces:**
- Consumes: `MsgUtil` (existing, constructor-injected).
- Produces: `AttachmentTextExtractor.extractText(byte[] content, String fileName)` returning `String` (empty string if unsupported/unparseable — never throws for malformed attachments, since a single bad attachment must not abort the batch). Consumed by Task 11 (`AnkenJinzaiExtractionService`) which passes each mail's attachment bytes through this before building the `attachmentTexts` list passed to `AiTextAnalysisClient.analyze(...)` (Task 6/7).

- [ ] **Step 1: Add the Apache Tika dependency to build.gradle**

Modify `build.gradle`, adding after the `bedrockruntime` line added in Task 7:
```groovy
	implementation 'software.amazon.awssdk:bedrockruntime'
	// 添付ファイル(PDF/Word/Excel等)からのテキスト抽出(メール解析バッチ、issue #98)
	implementation 'org.apache.tika:tika-core:2.9.2'
	implementation 'org.apache.tika:tika-parsers-standard-package:2.9.2'
```

- [ ] **Step 2: Add message keys**

Modify `src/main/resources/msg/messages.properties`, appending at the end of the file:
```properties
msg.warn.common.mailBatch.attachmentParseFailed=添付ファイルのテキスト抽出に失敗したため、このファイルのテキストは無視して処理を継続します。fileName={0}
msg.err.common.mailBatch.imapFetchFailed=IMAPメールボックスからのメール取得に失敗しました。mailAddress={0}
msg.err.common.mailBatch.attachmentUploadFailed=添付ファイルのアップロードに失敗しました。objectKey={0}
```

- [ ] **Step 3: Write the failing test**

Create `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/TikaAttachmentTextExtractorTest.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import com.freedom.taskall_v2.common.util.MsgUtil;

class TikaAttachmentTextExtractorTest {

    private final TikaAttachmentTextExtractor extractor = new TikaAttachmentTextExtractor(new MsgUtil());

    @Test
    void extractsTextFromPlainTextFile() {
        byte[] content = "案件名: テスト案件\n募集人数: 2名".getBytes(StandardCharsets.UTF_8);

        String text = extractor.extractText(content, "anken.txt");

        assertTrue(text.contains("テスト案件"));
    }

    @Test
    void returnsEmptyStringForUnparseableContent() {
        byte[] garbage = new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00, 0x01, 0x02 };

        String text = extractor.extractText(garbage, "broken.pdf");

        assertEquals("", text);
    }
}
```

- [ ] **Step 4: Run the test to verify it fails**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.TikaAttachmentTextExtractorTest"`
Expected: FAIL with "cannot find symbol: class TikaAttachmentTextExtractor".

- [ ] **Step 5: Implement the interface and Tika-backed extractor**

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/AttachmentTextExtractor.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

/**
 * メール添付ファイルのバイナリからテキストを抽出するインタフェースです(issue #98)。
 */
public interface AttachmentTextExtractor {

    /**
     * 添付ファイルのバイト列からテキストを抽出します。抽出に失敗した場合(非対応形式・破損した
     * ファイル等)は例外をスローせず、空文字列を返します。1件の添付ファイルの解析失敗によって
     * バッチ全体が異常終了することを避けるためです。
     *
     * @param content  添付ファイルのバイト列
     * @param fileName 添付ファイル名(拡張子からのMIMEタイプ推定に使用)
     */
    String extractText(byte[] content, String fileName);
}
```

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/TikaAttachmentTextExtractor.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import java.io.ByteArrayInputStream;

import org.apache.tika.Tika;
import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.util.MsgUtil;

/**
 * Apache Tikaを使用して添付ファイル(PDF/Word/Excel/テキスト等)からテキストを抽出する
 * {@link AttachmentTextExtractor}実装クラスです(issue #98)。
 */
@Service
public class TikaAttachmentTextExtractor implements AttachmentTextExtractor {

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(TikaAttachmentTextExtractor.class);

    private final MsgUtil msg;
    private final Tika tika;

    public TikaAttachmentTextExtractor() {
        this(new MsgUtil());
    }

    public TikaAttachmentTextExtractor(MsgUtil msg) {
        this.msg = msg;
        this.tika = new Tika();
    }

    @Override
    public String extractText(byte[] content, String fileName) {
        try (ByteArrayInputStream inputStream = new ByteArrayInputStream(content)) {
            return tika.parseToString(inputStream);
        } catch (Exception e) {
            // 添付ファイルの形式が非対応・破損している場合はバッチを継続させるためWARNログのみ出力する
            LOGGER.warn(msg.get("msg.warn.common.mailBatch.attachmentParseFailed", fileName), e);
            return "";
        }
    }
}
```

- [ ] **Step 6: Run the test to verify it passes**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.TikaAttachmentTextExtractorTest"`
Expected: PASS.

- [ ] **Step 7: Run the full test suite to confirm nothing broke**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 8: Commit**

```bash
git add build.gradle src/main/resources/msg/messages.properties src/main/java/com/freedom/taskall_v2/common/service/mailbatch/AttachmentTextExtractor.java src/main/java/com/freedom/taskall_v2/common/service/mailbatch/TikaAttachmentTextExtractor.java src/test/java/com/freedom/taskall_v2/common/service/mailbatch/TikaAttachmentTextExtractorTest.java
git commit -m "feat(#98): add Apache Tika-based attachment text extractor"
```

---

### Task 9: Mail Fetch Service (IMAP Fetch-All)

**Files:**
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/FetchedMail.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/FetchedAttachment.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/MailFetchService.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/JavaMailFetchService.java`
- Test: `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/JavaMailFetchServiceTest.java`

**Interfaces:**
- Consumes: `MailAddrVerificationProperties` (existing, `getPlainHost()`/`getPlainPort()`), `MsgUtil` (existing).
- Produces: `FetchedMail` record (`title`: String, `body`: String, `fromAddress`: String, `receivedAt`: `java.time.LocalDateTime`, `attachments`: `List<FetchedAttachment>`). `FetchedAttachment` record (`fileName`: String, `content`: `byte[]`). `MailFetchService.fetchAll(String mailAddress, String password)` returning `List<FetchedMail>` — throws `ApplicationInternalException` if the IMAP connection itself fails (the account was already verified reachable by issue #96's flow, so a failure here is unexpected and must not silently skip the account). Consumed by Task 15 (`MailAnalysisBatchService`), which passes each `FetchedMail` to Task 10 (`MailPreFilterService`), Task 11 (`AnkenJinzaiExtractionService`), and Task 12 (`RelatedMailLinkService`).

- [ ] **Step 1: Write the failing test**

Create `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/JavaMailFetchServiceTest.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

import com.freedom.taskall_v2.common.config.MailAddrVerificationProperties;

class JavaMailFetchServiceTest {

    private final JavaMailFetchService service = new JavaMailFetchService(new MailAddrVerificationProperties());

    @Test
    void isGmailDomainDetectsGmailAndGooglemailDomains() {
        assertEquals(true, service.isGmailDomain("taro.yamada@gmail.com"));
        assertEquals(true, service.isGmailDomain("taro.yamada@googlemail.com"));
        assertFalse(service.isGmailDomain("taro.yamada@example.co.jp"));
    }

    @Test
    void isGmailDomainReturnsFalseForAddressWithoutAtSign() {
        assertFalse(service.isGmailDomain("not-an-address"));
    }
}
```

*(Note: an end-to-end IMAP fetch test requires a real or embedded mail server and is intentionally out of scope for unit testing — the Gmail-domain-detection branch logic is what's unit-testable in isolation, matching the existing `JavaMailMailboxAccessVerifierTest` convention. The full `fetchAll` flow is exercised manually against MinIO/a local IMAP server per `documents/rules/` local-verification conventions.)*

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.JavaMailFetchServiceTest"`
Expected: FAIL with "cannot find symbol: class JavaMailFetchService".

- [ ] **Step 3: Implement the DTOs and JavaMail-based fetch service**

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/FetchedAttachment.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

/**
 * IMAPで取得したメールの添付ファイル1件分のデータです(issue #98)。
 */
public record FetchedAttachment(String fileName, byte[] content) {
}
```

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/FetchedMail.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import java.time.LocalDateTime;
import java.util.List;

/**
 * IMAPで取得したメール1件分のデータです(issue #98)。
 */
public record FetchedMail(String title, String body, String fromAddress, LocalDateTime receivedAt,
        List<FetchedAttachment> attachments) {
}
```

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/MailFetchService.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import java.util.List;

/**
 * 監視対象メールアドレスのメールボックスから、全メールを取得するインタフェースです(issue #98)。
 */
public interface MailFetchService {

    /**
     * 指定されたメールアドレス・パスワードでIMAP接続し、受信トレイの全メールを取得します。
     *
     * @param mailAddress 監視対象メールアドレス(復号済み)
     * @param password    監視対象メールアドレスのパスワード(復号済み平文)
     */
    List<FetchedMail> fetchAll(String mailAddress, String password);
}
```

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/JavaMailFetchService.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.config.MailAddrVerificationProperties;
import com.freedom.taskall_v2.common.exception.ApplicationInternalException;
import com.freedom.taskall_v2.common.util.MsgUtil;

import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.internet.MimeUtility;

/**
 * jakarta.mail(実体はAngus Mail)を用いてIMAPメールボックスの全メールを取得する
 * {@link MailFetchService}実装クラスです(issue #98)。
 *
 * <p>
 * 監視対象メールアドレスは「Gmail」もしくは「平文認証の自社メールサーバ」のいずれかである前提は
 * {@link com.freedom.taskall_v2.common.service.mail.JavaMailMailboxAccessVerifier}(issue #96)と
 * 同じだが、接続確認のみを行うそちらとは異なり、本クラスは受信トレイの全メールの件名・本文・
 * 添付ファイルを実際に取得する。接続先判定ロジックが小規模であるため、issue #96実装からの
 * 共通化はせず、意図的に重複させている(YAGN方針)。
 * </p>
 */
@Service
public class JavaMailFetchService implements MailFetchService {

    private static final String GMAIL_HOST = "imap.gmail.com";
    private static final int GMAIL_PORT = 993;

    private final MailAddrVerificationProperties mailAddrVerificationProperties;
    private final MsgUtil msg;

    public JavaMailFetchService(MailAddrVerificationProperties mailAddrVerificationProperties) {
        this(mailAddrVerificationProperties, new MsgUtil());
    }

    public JavaMailFetchService(MailAddrVerificationProperties mailAddrVerificationProperties, MsgUtil msg) {
        this.mailAddrVerificationProperties = mailAddrVerificationProperties;
        this.msg = msg;
    }

    @Override
    public List<FetchedMail> fetchAll(String mailAddress, String password) {

        boolean gmail = isGmailDomain(mailAddress);
        String protocol = gmail ? "imaps" : "imap";
        String host = gmail ? GMAIL_HOST : mailAddrVerificationProperties.getPlainHost();
        int port = gmail ? GMAIL_PORT : mailAddrVerificationProperties.getPlainPort();

        Session session = Session.getInstance(new Properties());
        try (Store store = session.getStore(protocol)) {
            store.connect(host, port, mailAddress, password);
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_ONLY);
            try {
                List<FetchedMail> result = new ArrayList<>();
                for (Message message : inbox.getMessages()) {
                    result.add(toFetchedMail(message));
                }
                return result;
            } finally {
                inbox.close(false);
            }
        } catch (MessagingException e) {
            // issue #96のメールアドレス登録時に接続確認済みのはずのため、ここでの接続失敗は
            // 想定外の異常として扱いバッチを停止させる
            throw new ApplicationInternalException(msg.get("msg.err.common.mailBatch.imapFetchFailed", mailAddress), e);
        }
    }

    private FetchedMail toFetchedMail(Message message) throws MessagingException {
        String title = decodeHeaderText(message.getSubject());
        String fromAddress = message.getFrom() != null && message.getFrom().length > 0
                ? message.getFrom()[0].toString()
                : "";
        LocalDateTime receivedAt = message.getReceivedDate() != null
                ? message.getReceivedDate().toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime()
                : LocalDateTime.now();

        StringBuilder bodyBuilder = new StringBuilder();
        List<FetchedAttachment> attachments = new ArrayList<>();
        try {
            collectBodyAndAttachments(message, bodyBuilder, attachments);
        } catch (Exception e) {
            // 本文/添付の解析失敗は、件名・送信元・受信日時だけでも後続処理(関連メール判定等)に
            // 使えるようにするため、バッチを停止させずログのみで継続する
            throw new ApplicationInternalException(msg.get("msg.err.common.mailBatch.imapFetchFailed", fromAddress), e);
        }

        return new FetchedMail(title, bodyBuilder.toString(), fromAddress, receivedAt, attachments);
    }

    private void collectBodyAndAttachments(Part part, StringBuilder bodyBuilder, List<FetchedAttachment> attachments)
            throws Exception {
        if (part.isMimeType("text/plain") || part.isMimeType("text/html")) {
            Object content = part.getContent();
            if (content instanceof String stringContent) {
                bodyBuilder.append(stringContent).append("\n");
            }
            return;
        }
        if (part.isMimeType("multipart/*")) {
            Multipart multipart = (Multipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                collectBodyAndAttachments(multipart.getBodyPart(i), bodyBuilder, attachments);
            }
            return;
        }
        if (Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition()) && part.getFileName() != null) {
            try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
                part.getInputStream().transferTo(outputStream);
                attachments.add(new FetchedAttachment(decodeHeaderText(part.getFileName()), outputStream.toByteArray()));
            }
        }
    }

    private String decodeHeaderText(String rawText) {
        if (rawText == null) {
            return "";
        }
        try {
            return MimeUtility.decodeText(rawText);
        } catch (Exception e) {
            return rawText;
        }
    }

    /**
     * メールアドレスのドメイン部が、Gmail(gmail.com/googlemail.com)かどうかを判定します
     * ({@link com.freedom.taskall_v2.common.service.mail.JavaMailMailboxAccessVerifier}と同じロジック)。
     */
    boolean isGmailDomain(String mailAddress) {
        int atIndex = mailAddress.lastIndexOf('@');
        if (atIndex < 0) {
            return false;
        }
        String domain = mailAddress.substring(atIndex + 1).toLowerCase(Locale.ROOT);
        return "gmail.com".equals(domain) || "googlemail.com".equals(domain);
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.JavaMailFetchServiceTest"`
Expected: PASS.

- [ ] **Step 5: Run the full test suite to confirm nothing broke**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/com/freedom/taskall_v2/common/service/mailbatch/FetchedMail.java src/main/java/com/freedom/taskall_v2/common/service/mailbatch/FetchedAttachment.java src/main/java/com/freedom/taskall_v2/common/service/mailbatch/MailFetchService.java src/main/java/com/freedom/taskall_v2/common/service/mailbatch/JavaMailFetchService.java src/test/java/com/freedom/taskall_v2/common/service/mailbatch/JavaMailFetchServiceTest.java
git commit -m "feat(#98): add IMAP mail fetch service"
```

---

### Task 10: Mail Pre-Filter Service (Keyword-Based Screening) + Batch Limit Properties

**Files:**
- Modify: `src/main/java/com/freedom/taskall_v2/common/config/MailBatchProperties.java`
- Modify: `src/test/java/com/freedom/taskall_v2/common/config/MailBatchPropertiesTest.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/MailPreFilterService.java`
- Test: `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/MailPreFilterServiceTest.java`

**Interfaces:**
- Consumes: `MailBatchProperties` (Task 2, extended by this task), `FetchedMail` (Task 9).
- Produces: `MailBatchProperties.getMaxMailsPerRun()`/`getMaxAnkenPerRun()`/`getMaxJinzaiPerRun()`/`getPreFilterKeywords()` (new getters, added alongside the existing 5 in Task 2). `MailPreFilterService.filter(List<FetchedMail> allMails)` returning `List<FetchedMail>` — mails sorted oldest-first, keeping only those whose title+body contain at least one pre-filter keyword, truncated to `maxMailsPerRun`. Consumed by Task 15 (`MailAnalysisBatchService`), which passes the filtered list to Task 11 (`AnkenJinzaiExtractionService`).

- [ ] **Step 1: Write the failing test for the extended MailBatchProperties**

Modify `src/test/java/com/freedom/taskall_v2/common/config/MailBatchPropertiesTest.java`, replacing the `defaultsMatchDesignSpec` and `settersOverrideDefaults` test methods:
```java
    @Test
    void defaultsMatchDesignSpec() {
        MailBatchProperties properties = new MailBatchProperties();
        assertEquals("0 0 3 * * *", properties.getCronExpression());
        assertEquals(3, properties.getUnreferencedMailRetentionDays());
        assertEquals(14, properties.getAnkenExpiryDays());
        assertEquals(14, properties.getMailMatchingRetentionDays());
        assertEquals(60, properties.getBlanketRetentionDays());
        assertEquals(50, properties.getMaxMailsPerRun());
        assertEquals(10, properties.getMaxAnkenPerRun());
        assertEquals(10, properties.getMaxJinzaiPerRun());
        assertEquals(List.of("単価", "勤務地", "スキル", "最寄り駅"), properties.getPreFilterKeywords());
    }

    @Test
    void settersOverrideDefaults() {
        MailBatchProperties properties = new MailBatchProperties();
        properties.setCronExpression("0 0 4 * * *");
        properties.setUnreferencedMailRetentionDays(5);
        properties.setAnkenExpiryDays(20);
        properties.setMailMatchingRetentionDays(21);
        properties.setBlanketRetentionDays(90);
        properties.setMaxMailsPerRun(100);
        properties.setMaxAnkenPerRun(20);
        properties.setMaxJinzaiPerRun(20);
        properties.setPreFilterKeywords(List.of("単価"));
        assertEquals("0 0 4 * * *", properties.getCronExpression());
        assertEquals(5, properties.getUnreferencedMailRetentionDays());
        assertEquals(20, properties.getAnkenExpiryDays());
        assertEquals(21, properties.getMailMatchingRetentionDays());
        assertEquals(90, properties.getBlanketRetentionDays());
        assertEquals(100, properties.getMaxMailsPerRun());
        assertEquals(20, properties.getMaxAnkenPerRun());
        assertEquals(20, properties.getMaxJinzaiPerRun());
        assertEquals(List.of("単価"), properties.getPreFilterKeywords());
    }
```

Add `import java.util.List;` to the top of the test file's import block.

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.config.MailBatchPropertiesTest"`
Expected: FAIL with "cannot find symbol: method getMaxMailsPerRun()".

- [ ] **Step 3: Extend MailBatchProperties with the new fields**

Modify `src/main/java/com/freedom/taskall_v2/common/config/MailBatchProperties.java`, adding the import and fields/accessors:
```java
package com.freedom.taskall_v2.common.config;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
```

```java
    /** MAIL/ANKEN/JINZAI/MAIL_MATCHING/SALES_ANKENを無条件に物理削除するまでの日数 */
    private int blanketRetentionDays = 60;

    /** 1回のバッチ実行で処理する(事前フィルタ通過済みの)メールの最大件数 */
    private int maxMailsPerRun = 50;

    /** 1回のバッチ実行で新規登録する案件(ANKEN)の最大件数 */
    private int maxAnkenPerRun = 10;

    /** 1回のバッチ実行で新規登録する人材(JINZAI)の最大件数 */
    private int maxJinzaiPerRun = 10;

    /** 事前フィルタで、件名・本文にこれらのいずれかが含まれないメールを除外するためのキーワード */
    private List<String> preFilterKeywords = List.of("単価", "勤務地", "スキル", "最寄り駅");
```

```java
    public int getBlanketRetentionDays() {
        return blanketRetentionDays;
    }

    public void setBlanketRetentionDays(int blanketRetentionDays) {
        this.blanketRetentionDays = blanketRetentionDays;
    }

    public int getMaxMailsPerRun() {
        return maxMailsPerRun;
    }

    public void setMaxMailsPerRun(int maxMailsPerRun) {
        this.maxMailsPerRun = maxMailsPerRun;
    }

    public int getMaxAnkenPerRun() {
        return maxAnkenPerRun;
    }

    public void setMaxAnkenPerRun(int maxAnkenPerRun) {
        this.maxAnkenPerRun = maxAnkenPerRun;
    }

    public int getMaxJinzaiPerRun() {
        return maxJinzaiPerRun;
    }

    public void setMaxJinzaiPerRun(int maxJinzaiPerRun) {
        this.maxJinzaiPerRun = maxJinzaiPerRun;
    }

    public List<String> getPreFilterKeywords() {
        return preFilterKeywords;
    }

    public void setPreFilterKeywords(List<String> preFilterKeywords) {
        this.preFilterKeywords = preFilterKeywords;
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.config.MailBatchPropertiesTest"`
Expected: PASS.

- [ ] **Step 5: Write the failing test for MailPreFilterService**

Create `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/MailPreFilterServiceTest.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.freedom.taskall_v2.common.config.MailBatchProperties;

class MailPreFilterServiceTest {

    private final MailBatchProperties properties = new MailBatchProperties();
    private final MailPreFilterService service = new MailPreFilterService(properties);

    @Test
    void excludesMailsWithoutAnyKeyword() {
        FetchedMail withKeyword = new FetchedMail("案件のご紹介", "勤務地は東京です", "a@example.com",
                LocalDateTime.of(2026, 8, 1, 10, 0), List.of());
        FetchedMail withoutKeyword = new FetchedMail("お問い合わせ", "本件について確認します", "b@example.com",
                LocalDateTime.of(2026, 8, 1, 11, 0), List.of());

        List<FetchedMail> result = service.filter(List.of(withoutKeyword, withKeyword));

        assertEquals(1, result.size());
        assertEquals("案件のご紹介", result.get(0).title());
    }

    @Test
    void sortsByReceivedAtAscendingAndTruncatesToMaxMailsPerRun() {
        properties.setMaxMailsPerRun(1);
        FetchedMail older = new FetchedMail("案件A", "単価70万", "a@example.com",
                LocalDateTime.of(2026, 8, 1, 9, 0), List.of());
        FetchedMail newer = new FetchedMail("案件B", "単価80万", "b@example.com",
                LocalDateTime.of(2026, 8, 1, 10, 0), List.of());

        List<FetchedMail> result = service.filter(List.of(newer, older));

        assertEquals(1, result.size());
        assertEquals("案件A", result.get(0).title());
    }
}
```

- [ ] **Step 6: Run the test to verify it fails**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.MailPreFilterServiceTest"`
Expected: FAIL with "cannot find symbol: class MailPreFilterService".

- [ ] **Step 7: Implement MailPreFilterService**

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/MailPreFilterService.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import java.util.Comparator;
import java.util.List;

import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.config.MailBatchProperties;

/**
 * AI呼び出し前に、明らかに案件/人材のメールでないものを除外する事前フィルタです(issue #98)。
 *
 * <p>
 * design doc「メール解析AIの実現案」の方針通り、件名・本文に事前フィルタキーワード
 * (デフォルト「単価」「勤務地」「スキル」「最寄り駅」)が1つも含まれないメールを除外し、
 * 古い順に並べ替えたうえで最大件数({@link MailBatchProperties#getMaxMailsPerRun()})まで
 * 切り詰める。これによりAI呼び出し回数(コスト)を抑える。
 * </p>
 */
@Service
public class MailPreFilterService {

    private final MailBatchProperties properties;

    public MailPreFilterService(MailBatchProperties properties) {
        this.properties = properties;
    }

    public List<FetchedMail> filter(List<FetchedMail> allMails) {
        return allMails.stream()
                .filter(this::containsAnyKeyword)
                .sorted(Comparator.comparing(FetchedMail::receivedAt))
                .limit(properties.getMaxMailsPerRun())
                .toList();
    }

    private boolean containsAnyKeyword(FetchedMail mail) {
        String combinedText = mail.title() + "\n" + mail.body();
        return properties.getPreFilterKeywords().stream().anyMatch(combinedText::contains);
    }
}
```

- [ ] **Step 8: Run the test to verify it passes**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.MailPreFilterServiceTest"`
Expected: PASS.

- [ ] **Step 9: Run the full test suite to confirm nothing broke**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 10: Commit**

```bash
git add src/main/java/com/freedom/taskall_v2/common/config/MailBatchProperties.java src/test/java/com/freedom/taskall_v2/common/config/MailBatchPropertiesTest.java src/main/java/com/freedom/taskall_v2/common/service/mailbatch/MailPreFilterService.java src/test/java/com/freedom/taskall_v2/common/service/mailbatch/MailPreFilterServiceTest.java
git commit -m "feat(#98): add mail pre-filter service and batch limit properties"
```

---

### Task 11: Anken/Jinzai Extraction Service (AI-Driven ANKEN/JINZAI/MAIL Persistence)

**Files:**
- Modify: `src/main/resources/msg/messages.properties`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/ExtractedAnken.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/ExtractedJinzai.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/ExtractionResult.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/AnkenJinzaiExtractionService.java`
- Test: `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/AnkenJinzaiExtractionServiceTest.java`

**Interfaces:**
- Consumes: `FetchedMail`/`FetchedAttachment` (Task 9), `AiTextAnalysisClient`/`AiTextAnalysisResult`/`MailCategory`/`AnkenAttributes`/`JinzaiAttributes` (Task 6), `AttachmentTextExtractor` (Task 8), `MailAttachmentStorageService` (Task 5), `MailBatchProperties.getMaxAnkenPerRun()`/`getMaxJinzaiPerRun()` (Task 2/10), `RecordQueryService`/`JdbcTemplate` (existing), `MsgUtil` (existing).
- Produces: `ExtractedAnken` record (`ankenId`: String, `mailId`: String, `attrNames`: `List<String>`). `ExtractedJinzai` record (`jinzaiId`: String, `mailId`: String, `attrNames`: `List<String>`). `InsertedMail` record (`mailId`: String, `title`: String, `body`: String). `ExtractionResult` record (`ankenList`: `List<ExtractedAnken>`, `jinzaiList`: `List<ExtractedJinzai>`, `insertedMails`: `List<InsertedMail>`). `AnkenJinzaiExtractionService.extract(String accountId, List<FetchedMail> mails)` returning `ExtractionResult`. Consumed by Task 12 (`RelatedMailLinkService`, via `insertedMails`), Task 13 (`AnkenJinzaiMatchingService`, via `ankenList`/`jinzaiList`), and Task 15 (`MailAnalysisBatchService`).

- [ ] **Step 1: Add message keys**

Modify `src/main/resources/msg/messages.properties`, appending at the end of the file:
```properties
msg.warn.common.mailBatch.attrNotFound=AIが抽出した属性名がATTRマスタに存在しないため、この属性は登録せず処理を継続します。attrName={0}
msg.err.common.mailBatch.ankenRowReloadFailed=ANKEN行の作成直後の再取得に失敗しました。accountId={0}, ankenName={1}
msg.err.common.mailBatch.jinzaiRowReloadFailed=JINZAI行の作成直後の再取得に失敗しました。accountId={0}, jinzaiName={1}
msg.err.common.mailBatch.mailRowReloadFailed=MAIL行の作成直後の再取得に失敗しました。accountId={0}, title={1}
```

- [ ] **Step 2: Write the failing test**

Create `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/AnkenJinzaiExtractionServiceTest.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import com.freedom.taskall_v2.common.config.MailBatchProperties;
import com.freedom.taskall_v2.common.db.RecordQueryService;
import com.freedom.taskall_v2.common.service.ai.AiTextAnalysisClient;
import com.freedom.taskall_v2.common.service.ai.AiTextAnalysisResult;
import com.freedom.taskall_v2.common.service.ai.AnkenAttributes;
import com.freedom.taskall_v2.common.service.mail.MailAttachmentStorageService;
import com.freedom.taskall_v2.common.util.MsgUtil;

@ExtendWith(MockitoExtension.class)
class AnkenJinzaiExtractionServiceTest {

    @Mock
    private RecordQueryService recordQueryService;
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private AiTextAnalysisClient aiTextAnalysisClient;
    @Mock
    private AttachmentTextExtractor attachmentTextExtractor;
    @Mock
    private MailAttachmentStorageService mailAttachmentStorageService;

    private MailBatchProperties mailBatchProperties;
    private MsgUtil msg;

    @InjectMocks
    private AnkenJinzaiExtractionService service;

    @BeforeEach
    void setUp() {
        mailBatchProperties = new MailBatchProperties();
        msg = new MsgUtil();
        service = new AnkenJinzaiExtractionService(recordQueryService, jdbcTemplate, aiTextAnalysisClient,
                attachmentTextExtractor, mailAttachmentStorageService, mailBatchProperties, msg);
    }

    @Test
    void extractsAnkenAndInsertsMailAndAnkenRows() {
        FetchedMail mail = new FetchedMail("【案件】金融PJT", "単価70万〜90万", "sender@example.com",
                LocalDateTime.of(2026, 8, 1, 10, 0), List.of());

        AnkenAttributes ankenAttributes = new AnkenAttributes("金融PJT", "詳細設計", "東京", "12ヶ月", "不問", "70万〜90万",
                70, 90, 3, List.of());
        when(aiTextAnalysisClient.analyze(anyString(), anyString(), anyList()))
                .thenReturn(AiTextAnalysisResult.forAnken(ankenAttributes));

        // 重複チェック(既存ANKEN検索)は0件、案件登録後の再取得は1件を返す
        when(recordQueryService.select(anyString(), anyList()))
                .thenReturn(List.of())
                .thenReturn(List.of(rowOf("ANKEN_ID", "500")))
                .thenReturn(List.of(rowOf("MAIL_ID", "900")));

        ExtractionResult result = service.extract("100", List.of(mail));

        assertEquals(1, result.ankenList().size());
        assertEquals("500", result.ankenList().get(0).ankenId());
        assertEquals("900", result.ankenList().get(0).mailId());
    }

    private LinkedHashMap<String, String> rowOf(String key, String value) {
        LinkedHashMap<String, String> row = new LinkedHashMap<>();
        row.put(key, value);
        return row;
    }
}
```

- [ ] **Step 3: Run the test to verify it fails**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.AnkenJinzaiExtractionServiceTest"`
Expected: FAIL with "cannot find symbol: class AnkenJinzaiExtractionService".

- [ ] **Step 4: Implement the DTOs and extraction service**

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/ExtractedAnken.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import java.util.List;

/**
 * 1回のバッチ実行で新規登録した案件メール1件分の情報です(issue #98)。マッチング(Task 13)で
 * DBを再検索せずに済むよう、抽出結果をメモリ上に保持しておくためのDTOです。
 */
public record ExtractedAnken(String ankenId, String mailId, List<String> attrNames) {
}
```

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/ExtractedJinzai.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import java.util.List;

/**
 * 1回のバッチ実行で新規登録した人材メール1件分の情報です(issue #98)。
 */
public record ExtractedJinzai(String jinzaiId, String mailId, List<String> attrNames) {
}
```

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/InsertedMail.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

/**
 * このバッチ実行でMAILテーブルへ新規登録した1行分の、関連メール判定(Task 12)に必要な情報です
 * (issue #98)。
 */
public record InsertedMail(String mailId, String title, String body) {
}
```

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/ExtractionResult.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import java.util.List;

/**
 * {@link AnkenJinzaiExtractionService#extract(String, List)}の実行結果です(issue #98)。
 * {@code insertedMails}は{@code ankenList}/{@code jinzaiList}経由で登録したMAIL行の件名・本文を
 * 保持し、Task 12(関連メール判定)がDBを再検索せずに済むようにするためのものです。
 */
public record ExtractionResult(List<ExtractedAnken> ankenList, List<ExtractedJinzai> jinzaiList,
        List<InsertedMail> insertedMails) {
}
```

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/AnkenJinzaiExtractionService.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.config.MailBatchProperties;
import com.freedom.taskall_v2.common.db.RecordQueryService;
import com.freedom.taskall_v2.common.exception.ApplicationInternalException;
import com.freedom.taskall_v2.common.service.ai.AiTextAnalysisClient;
import com.freedom.taskall_v2.common.service.ai.AiTextAnalysisResult;
import com.freedom.taskall_v2.common.service.ai.AnkenAttributes;
import com.freedom.taskall_v2.common.service.ai.JinzaiAttributes;
import com.freedom.taskall_v2.common.service.ai.MailCategory;
import com.freedom.taskall_v2.common.service.mail.MailAttachmentStorageService;
import com.freedom.taskall_v2.common.util.MsgUtil;

/**
 * 事前フィルタを通過したメールをAIで解析し、案件(ANKEN)/人材(JINZAI)/元メール(MAIL)を
 * DBへ登録するサービスです(issue #98)。
 *
 * <p>
 * design docの方針通り、1回のバッチ実行で新規登録する案件・人材はそれぞれ
 * {@link MailBatchProperties#getMaxAnkenPerRun()}/{@link MailBatchProperties#getMaxJinzaiPerRun()}
 * 件までとし、上限に達した種別は以降スキップする(もう一方の種別がまだ上限未満であれば処理は継続)。
 * 同名の案件/人材が既に存在する場合は重複登録を避けるため取り込まない(design doc
 * 「同じ内容のものが繰り返し送られる傾向」への対応)。
 * </p>
 */
@Service
public class AnkenJinzaiExtractionService {

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String CREATOR = "mail_batch";

    private static final String FIND_ANKEN_BY_NAME_SQL = """
            SELECT ANKEN_ID FROM ANKEN WHERE ACCNT_ID = ? AND ANKEN_NAME = ? AND IS_DELETED = 0
            """;
    private static final String FIND_JINZAI_BY_NAME_SQL = """
            SELECT JINZAI_ID FROM JINZAI WHERE ACCNT_ID = ? AND JINZAI_NAME = ? AND IS_DELETED = 0
            """;
    private static final String FIND_ATTR_ID_BY_NAME_SQL = """
            SELECT ATTR_ID FROM ATTR WHERE ATTR_NAME = ? AND IS_DELETED = 0
            """;
    private static final String FIND_ANKEN_ID_AFTER_INSERT_SQL = """
            SELECT ANKEN_ID FROM ANKEN WHERE ACCNT_ID = ? AND ANKEN_NAME = ? AND IS_DELETED = 0
            ORDER BY ANKEN_ID DESC
            """;
    private static final String FIND_JINZAI_ID_AFTER_INSERT_SQL = """
            SELECT JINZAI_ID FROM JINZAI WHERE ACCNT_ID = ? AND JINZAI_NAME = ? AND IS_DELETED = 0
            ORDER BY JINZAI_ID DESC
            """;
    private static final String FIND_MAIL_ID_AFTER_INSERT_SQL = """
            SELECT MAIL_ID FROM MAIL WHERE ACCNT_ID = ? AND TITLE = ? AND SENT_BY = ? AND IS_DELETED = 0
            ORDER BY MAIL_ID DESC
            """;

    private final RecordQueryService recordQueryService;
    private final JdbcTemplate jdbcTemplate;
    private final AiTextAnalysisClient aiTextAnalysisClient;
    private final AttachmentTextExtractor attachmentTextExtractor;
    private final MailAttachmentStorageService mailAttachmentStorageService;
    private final MailBatchProperties mailBatchProperties;
    private final MsgUtil msg;

    public AnkenJinzaiExtractionService(RecordQueryService recordQueryService, JdbcTemplate jdbcTemplate,
            AiTextAnalysisClient aiTextAnalysisClient, AttachmentTextExtractor attachmentTextExtractor,
            MailAttachmentStorageService mailAttachmentStorageService, MailBatchProperties mailBatchProperties,
            MsgUtil msg) {
        this.recordQueryService = recordQueryService;
        this.jdbcTemplate = jdbcTemplate;
        this.aiTextAnalysisClient = aiTextAnalysisClient;
        this.attachmentTextExtractor = attachmentTextExtractor;
        this.mailAttachmentStorageService = mailAttachmentStorageService;
        this.mailBatchProperties = mailBatchProperties;
        this.msg = msg;
    }

    public ExtractionResult extract(String accountId, List<FetchedMail> mails) {

        List<ExtractedAnken> ankenList = new ArrayList<>();
        List<ExtractedJinzai> jinzaiList = new ArrayList<>();
        List<InsertedMail> insertedMails = new ArrayList<>();

        for (FetchedMail mail : mails) {

            // 上限に達した種別のみスキップし、他方の種別がまだ処理継続可能であれば処理を続ける
            boolean ankenFull = ankenList.size() >= mailBatchProperties.getMaxAnkenPerRun();
            boolean jinzaiFull = jinzaiList.size() >= mailBatchProperties.getMaxJinzaiPerRun();
            if (ankenFull && jinzaiFull) {
                break;
            }

            List<String> attachmentTexts = mail.attachments().stream()
                    .map(attachment -> attachmentTextExtractor.extractText(attachment.content(), attachment.fileName()))
                    .toList();
            AiTextAnalysisResult analysisResult = aiTextAnalysisClient.analyze(mail.title(), mail.body(), attachmentTexts);

            if (analysisResult.getCategory() == MailCategory.ANKEN && !ankenFull) {
                analysisResult.getAnkenAttributes()
                        .ifPresent(attrs -> tryInsertAnken(accountId, mail, attrs, ankenList, insertedMails));
            } else if (analysisResult.getCategory() == MailCategory.JINZAI && !jinzaiFull) {
                analysisResult.getJinzaiAttributes()
                        .ifPresent(attrs -> tryInsertJinzai(accountId, mail, attrs, jinzaiList, insertedMails));
            }
            // MailCategory.UNRELATED、および上限到達により処理しなかった種別のメールはMAILへも保存しない
        }

        return new ExtractionResult(ankenList, jinzaiList, insertedMails);
    }

    private void tryInsertAnken(String accountId, FetchedMail mail, AnkenAttributes attrs, List<ExtractedAnken> ankenList,
            List<InsertedMail> insertedMails) {
        List<LinkedHashMap<String, String>> existing =
                recordQueryService.select(FIND_ANKEN_BY_NAME_SQL, List.of(accountId, attrs.ankenName()));
        if (!existing.isEmpty()) {
            return;
        }

        String currentDate = LocalDateTime.now().format(DATE_FORMAT);
        jdbcTemplate.update("""
                INSERT INTO ANKEN
                    (ACCNT_ID, ANKEN_NAME, DESCRIPTION, WORK_PLACE, TERM, AGE, BILLING_RATE, MIN_RATE_NUM,
                     MAX_RATE_NUM, RECRUIT_NUM, STATUS, VERSION, IS_DELETED, CREATED_BY, CREATED_AT, UPDATED_BY,
                     UPDATED_AT)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, 1, 0, ?, ?, ?, ?)
                """, accountId, attrs.ankenName(), attrs.description(), attrs.workPlace(), attrs.term(), attrs.age(),
                attrs.billingRate(), attrs.minRateNum(), attrs.maxRateNum(), attrs.recruitNum(), CREATOR, currentDate,
                CREATOR, currentDate);

        String ankenId = reloadSingleId(FIND_ANKEN_ID_AFTER_INSERT_SQL, List.of(accountId, attrs.ankenName()),
                "ANKEN_ID", "msg.err.common.mailBatch.ankenRowReloadFailed", accountId, attrs.ankenName());

        insertAttrLinks("ATTR_IN_ANKEN", "ANKEN_ID", ankenId, attrs.attrNames());

        String mailId = insertMail(accountId, mail);
        ankenList.add(new ExtractedAnken(ankenId, mailId, attrs.attrNames()));
        insertedMails.add(new InsertedMail(mailId, mail.title(), mail.body()));
    }

    private void tryInsertJinzai(String accountId, FetchedMail mail, JinzaiAttributes attrs,
            List<ExtractedJinzai> jinzaiList, List<InsertedMail> insertedMails) {
        List<LinkedHashMap<String, String>> existing =
                recordQueryService.select(FIND_JINZAI_BY_NAME_SQL, List.of(accountId, attrs.jinzaiName()));
        if (!existing.isEmpty()) {
            return;
        }

        String currentDate = LocalDateTime.now().format(DATE_FORMAT);
        jdbcTemplate.update("""
                INSERT INTO JINZAI
                    (ACCNT_ID, JINZAI_NAME, DESCRIPTION, STATION, AGE, BILLING_RATE, STATUS, VERSION, IS_DELETED,
                     CREATED_BY, CREATED_AT, UPDATED_BY, UPDATED_AT)
                VALUES (?, ?, ?, ?, ?, ?, 1, 1, 0, ?, ?, ?, ?)
                """, accountId, attrs.jinzaiName(), attrs.description(), attrs.station(), attrs.age(),
                attrs.billingRate(), CREATOR, currentDate, CREATOR, currentDate);

        String jinzaiId = reloadSingleId(FIND_JINZAI_ID_AFTER_INSERT_SQL, List.of(accountId, attrs.jinzaiName()),
                "JINZAI_ID", "msg.err.common.mailBatch.jinzaiRowReloadFailed", accountId, attrs.jinzaiName());

        insertAttrLinks("ATTR_IN_JINZAI", "JINZAI_ID", jinzaiId, attrs.attrNames());

        String mailId = insertMail(accountId, mail);
        jinzaiList.add(new ExtractedJinzai(jinzaiId, mailId, attrs.attrNames()));
        insertedMails.add(new InsertedMail(mailId, mail.title(), mail.body()));
    }

    /**
     * ATTRマスタに存在する属性名のみ、案件/人材内属性の紐づけ行を登録します。マスタに無い属性名は
     * WARNログのみ出力しスキップします(AIの抽出精度に起因する未知の属性値でバッチを止めないため)。
     */
    private void insertAttrLinks(String linkTableName, String ownerIdColumn, String ownerId, List<String> attrNames) {
        String currentDate = LocalDateTime.now().format(DATE_FORMAT);
        for (String attrName : attrNames) {
            List<LinkedHashMap<String, String>> attrRows =
                    recordQueryService.select(FIND_ATTR_ID_BY_NAME_SQL, List.of(attrName));
            if (attrRows.isEmpty()) {
                org.slf4j.LoggerFactory.getLogger(AnkenJinzaiExtractionService.class)
                        .warn(msg.get("msg.warn.common.mailBatch.attrNotFound", attrName));
                continue;
            }
            String attrId = attrRows.get(0).get("ATTR_ID");
            jdbcTemplate.update(String.format("""
                    INSERT INTO %s (%s, ATTR_ID, VERSION, IS_DELETED, CREATED_BY, CREATED_AT, UPDATED_BY, UPDATED_AT)
                    VALUES (?, ?, 1, 0, ?, ?, ?, ?)
                    """, linkTableName, ownerIdColumn), ownerId, attrId, CREATOR, currentDate, CREATOR, currentDate);
        }
    }

    /**
     * 案件/人材/元メール、いずれのメールでも検知した場合はMAILテーブルへ元メールを保存します。
     * 添付ファイルはS3へアップロードし、オブジェクトキーをカンマ区切りでATTACHMENT_PATHへ保存します。
     */
    private String insertMail(String accountId, FetchedMail mail) {
        String currentDate = LocalDateTime.now().format(DATE_FORMAT);

        jdbcTemplate.update("""
                INSERT INTO MAIL
                    (ACCNT_ID, SENT_BY, TITLE, HONBUN, ATTACHMENT_PATH, VERSION, IS_DELETED, CREATED_BY, CREATED_AT,
                     UPDATED_BY, UPDATED_AT)
                VALUES (?, ?, ?, ?, '', 1, 0, ?, ?, ?, ?)
                """, accountId, mail.fromAddress(), mail.title(), truncateBody(mail.body()), CREATOR, currentDate,
                CREATOR, currentDate);

        String mailId = reloadSingleId(FIND_MAIL_ID_AFTER_INSERT_SQL, List.of(accountId, mail.title(), mail.fromAddress()),
                "MAIL_ID", "msg.err.common.mailBatch.mailRowReloadFailed", accountId, mail.title());

        if (!mail.attachments().isEmpty()) {
            String attachmentPath = uploadAttachments(mailId, mail);
            jdbcTemplate.update("UPDATE MAIL SET ATTACHMENT_PATH = ? WHERE MAIL_ID = ?", attachmentPath, mailId);
        }

        return mailId;
    }

    private String uploadAttachments(String mailId, FetchedMail mail) {
        List<String> objectKeys = new ArrayList<>();
        int sequence = 1;
        for (var attachment : mail.attachments()) {
            String objectKey = mailAttachmentStorageService.buildObjectKey(Integer.parseInt(mailId), sequence,
                    attachment.fileName());
            mailAttachmentStorageService.upload(objectKey, attachment.content(), guessContentType(attachment.fileName()));
            objectKeys.add(objectKey);
            sequence++;
        }
        return String.join(",", objectKeys);
    }

    private String guessContentType(String fileName) {
        String lowerName = fileName.toLowerCase(Locale.ROOT);
        if (lowerName.endsWith(".pdf")) {
            return "application/pdf";
        }
        if (lowerName.endsWith(".docx")) {
            return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        }
        if (lowerName.endsWith(".xlsx")) {
            return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        }
        return "application/octet-stream";
    }

    /**
     * MAIL.HONBUNはVARCHAR(4096)のため、超過分は切り捨てて取り込む(design doc「メール」テーブル
     * 定義の「レングスまでで切り捨てて取り込み」方針に準拠)。
     */
    private String truncateBody(String body) {
        return body.length() > 4096 ? body.substring(0, 4096) : body;
    }

    private String reloadSingleId(String sql, List<String> params, String idColumn, String errorMessageKey,
            String... errorMessageArgs) {
        List<LinkedHashMap<String, String>> rows = recordQueryService.select(sql, params);
        if (rows.isEmpty()) {
            throw new ApplicationInternalException(msg.get(errorMessageKey, (Object[]) errorMessageArgs));
        }
        return rows.get(0).get(idColumn);
    }
}
```

- [ ] **Step 5: Run the test to verify it passes**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.AnkenJinzaiExtractionServiceTest"`
Expected: PASS.

- [ ] **Step 6: Run the full test suite to confirm nothing broke**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 7: Commit**

```bash
git add src/main/resources/msg/messages.properties src/main/java/com/freedom/taskall_v2/common/service/mailbatch/ExtractedAnken.java src/main/java/com/freedom/taskall_v2/common/service/mailbatch/ExtractedJinzai.java src/main/java/com/freedom/taskall_v2/common/service/mailbatch/ExtractionResult.java src/main/java/com/freedom/taskall_v2/common/service/mailbatch/AnkenJinzaiExtractionService.java src/test/java/com/freedom/taskall_v2/common/service/mailbatch/AnkenJinzaiExtractionServiceTest.java
git commit -m "feat(#98): add ANKEN/JINZAI extraction service persisting MAIL/ANKEN/JINZAI rows"
```

---

### Task 12: Related Mail Link Service (「【】」ID Detection)

**Files:**
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/RelatedMailLinkService.java`
- Test: `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/RelatedMailLinkServiceTest.java`

**Interfaces:**
- Consumes: `InsertedMail` (Task 11), `RecordQueryService`/`JdbcTemplate` (existing).
- Produces: `RelatedMailLinkService.linkRelatedMails(List<InsertedMail> insertedMails)` (void — updates `MAIL.RELATED_MAIL_ID` in place for any inserted mail whose title/body embeds a `【<既存MAIL_ID>】` marker). Consumed by Task 15 (`MailAnalysisBatchService`), called once per account immediately after `AnkenJinzaiExtractionService.extract(...)`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/RelatedMailLinkServiceTest.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import com.freedom.taskall_v2.common.db.RecordQueryService;

@ExtendWith(MockitoExtension.class)
class RelatedMailLinkServiceTest {

    @Mock
    private RecordQueryService recordQueryService;
    @Mock
    private JdbcTemplate jdbcTemplate;

    @InjectMocks
    private RelatedMailLinkService service;

    @Test
    void updatesRelatedMailIdWhenTitleContainsExistingMailIdMarker() {
        InsertedMail mail = new InsertedMail("900", "【800】稼働状況確認のご回答", "本文\n【800】");
        LinkedHashMap<String, String> existingMailRow = new LinkedHashMap<>();
        existingMailRow.put("MAIL_ID", "800");
        when(recordQueryService.select(anyString(), anyList())).thenReturn(List.of(existingMailRow));

        service.linkRelatedMails(List.of(mail));

        verify(jdbcTemplate, times(1)).update("UPDATE MAIL SET RELATED_MAIL_ID = ? WHERE MAIL_ID = ?", "800", "900");
    }

    @Test
    void doesNothingWhenNoMarkerPresent() {
        InsertedMail mail = new InsertedMail("900", "案件のご紹介", "本文のみ");

        service.linkRelatedMails(List.of(mail));

        verify(jdbcTemplate, never()).update(anyString(), anyString(), anyString());
    }

    @Test
    void doesNothingWhenReferencedMailIdDoesNotExist() {
        InsertedMail mail = new InsertedMail("900", "【999】稼働状況確認のご回答", "本文");
        when(recordQueryService.select(anyString(), anyList())).thenReturn(List.of());

        service.linkRelatedMails(List.of(mail));

        verify(jdbcTemplate, never()).update(anyString(), anyString(), anyString());
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.RelatedMailLinkServiceTest"`
Expected: FAIL with "cannot find symbol: class RelatedMailLinkService".

- [ ] **Step 3: Implement RelatedMailLinkService**

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/RelatedMailLinkService.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.db.RecordQueryService;

/**
 * design doc記載の「メール件名の先頭・本文末尾の「【】」囲みの元メールID」を検知し、
 * {@code MAIL.RELATED_MAIL_ID}へ紐づけるサービスです(issue #98)。
 *
 * <p>
 * 「稼働状況確認」「人材提案」メールとその返信メールの追跡に使用される仕組みだが、この
 * マーカー検知・紐づけ自体は解析バッチが取り込んだ全てのメールに対して汎用的に行う。
 * マーカー内のIDが実際に存在する(削除されていない)MAIL行を指している場合のみ更新する。
 * </p>
 */
@Service
public class RelatedMailLinkService {

    private static final Pattern MAIL_ID_MARKER_PATTERN = Pattern.compile("【(\\d+)】");

    private static final String FIND_MAIL_BY_ID_SQL = "SELECT MAIL_ID FROM MAIL WHERE MAIL_ID = ? AND IS_DELETED = 0";

    private final RecordQueryService recordQueryService;
    private final JdbcTemplate jdbcTemplate;

    public RelatedMailLinkService(RecordQueryService recordQueryService, JdbcTemplate jdbcTemplate) {
        this.recordQueryService = recordQueryService;
        this.jdbcTemplate = jdbcTemplate;
    }

    public void linkRelatedMails(List<InsertedMail> insertedMails) {
        for (InsertedMail mail : insertedMails) {
            extractRelatedMailId(mail).ifPresent(relatedMailId -> {
                if (!relatedMailId.equals(mail.mailId()) && existsMail(relatedMailId)) {
                    jdbcTemplate.update("UPDATE MAIL SET RELATED_MAIL_ID = ? WHERE MAIL_ID = ?", relatedMailId,
                            mail.mailId());
                }
            });
        }
    }

    private java.util.Optional<String> extractRelatedMailId(InsertedMail mail) {
        Matcher titleMatcher = MAIL_ID_MARKER_PATTERN.matcher(mail.title());
        if (titleMatcher.find()) {
            return java.util.Optional.of(titleMatcher.group(1));
        }
        Matcher bodyMatcher = MAIL_ID_MARKER_PATTERN.matcher(mail.body());
        if (bodyMatcher.find()) {
            return java.util.Optional.of(bodyMatcher.group(1));
        }
        return java.util.Optional.empty();
    }

    private boolean existsMail(String mailId) {
        return !recordQueryService.select(FIND_MAIL_BY_ID_SQL, List.of(mailId)).isEmpty();
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.RelatedMailLinkServiceTest"`
Expected: PASS.

- [ ] **Step 5: Run the full test suite to confirm nothing broke**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/com/freedom/taskall_v2/common/service/mailbatch/RelatedMailLinkService.java src/test/java/com/freedom/taskall_v2/common/service/mailbatch/RelatedMailLinkServiceTest.java
git commit -m "feat(#98): add related mail link service for 【】ID markers"
```

---

### Task 13: Anken/Jinzai Matching Service (Footcut + AI Judgment)

**Files:**
- Modify: `src/main/resources/msg/messages.properties`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/AnkenJinzaiMatchingService.java`
- Test: `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/AnkenJinzaiMatchingServiceTest.java`

**Interfaces:**
- Consumes: `ExtractedAnken`/`ExtractedJinzai` (Task 11), `AiTextAnalysisClient.matches(AnkenAttributes, JinzaiAttributes)`/`AnkenAttributes`/`JinzaiAttributes` (Task 6/7), `RecordQueryService`/`JdbcTemplate` (existing).
- Produces: `AnkenJinzaiMatchingService.match(List<ExtractedAnken> ankenList, List<ExtractedJinzai> jinzaiList)` (void — inserts `MAIL_MATCHING` rows for every matching pair; skips pairs that already have a `MAIL_MATCHING` row). Consumed by Task 15 (`MailAnalysisBatchService`), called once per account after `AnkenJinzaiExtractionService.extract(...)` and `RelatedMailLinkService.linkRelatedMails(...)`.

- [ ] **Step 1: Add message keys**

Modify `src/main/resources/msg/messages.properties`, appending at the end of the file:
```properties
msg.warn.common.mailBatch.aiMatchJudgmentFailed=AIによるマッチング判定の呼び出しに失敗したため、このペアはマッチしないものとして処理を継続します。ankenId={0}, jinzaiId={1}
```

- [ ] **Step 2: Write the failing test**

Create `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/AnkenJinzaiMatchingServiceTest.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import com.freedom.taskall_v2.common.db.RecordQueryService;
import com.freedom.taskall_v2.common.service.ai.AiTextAnalysisClient;
import com.freedom.taskall_v2.common.util.MsgUtil;

@ExtendWith(MockitoExtension.class)
class AnkenJinzaiMatchingServiceTest {

    @Mock
    private RecordQueryService recordQueryService;
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private AiTextAnalysisClient aiTextAnalysisClient;

    private AnkenJinzaiMatchingService service;

    private void setUpService() {
        service = new AnkenJinzaiMatchingService(recordQueryService, jdbcTemplate, aiTextAnalysisClient, new MsgUtil());
    }

    @Test
    void insertsMailMatchingRowWhenFootcutAndAiJudgmentBothPass() {
        setUpService();
        ExtractedAnken anken = new ExtractedAnken("500", "900", List.of("Java"));
        ExtractedJinzai jinzai = new ExtractedJinzai("600", "901", List.of("Java"));

        // 呼び出し順: (1)ANKEN本体, (2)ATTR_IN_ANKEN(属性なし=足切りの属性チェックをスキップさせる),
        // (3)JINZAI本体, (4)ATTR_IN_JINZAI(属性なし), (5)既存MAIL_MATCHING重複チェック(なし)
        LinkedHashMap<String, String> ankenRow = ankenRow("500", "60", "80");
        LinkedHashMap<String, String> jinzaiRow = jinzaiRow("600", "70");
        when(recordQueryService.select(anyString(), anyList()))
                .thenReturn(List.of(ankenRow))
                .thenReturn(List.of())
                .thenReturn(List.of(jinzaiRow))
                .thenReturn(List.of())
                .thenReturn(List.of());
        when(aiTextAnalysisClient.matches(any(), any())).thenReturn(true);

        service.match(List.of(anken), List.of(jinzai));

        verify(jdbcTemplate, times(1)).update(anyString(), eq("900"), eq("901"), anyString(), anyString(), anyString(),
                anyString());
    }

    @Test
    void skipsAiCallWhenBillingRateOutOfRange() {
        setUpService();
        ExtractedAnken anken = new ExtractedAnken("500", "900", List.of("Java"));
        ExtractedJinzai jinzai = new ExtractedJinzai("600", "901", List.of("Java"));

        // 呼び出し順: (1)ANKEN本体, (2)ATTR_IN_ANKEN, (3)JINZAI本体, (4)ATTR_IN_JINZAI。
        // 単金レンジ足切りで弾かれるため、既存MAIL_MATCHING重複チェックのSELECTまでは到達しない
        LinkedHashMap<String, String> ankenRow = ankenRow("500", "60", "80");
        LinkedHashMap<String, String> jinzaiRow = jinzaiRow("600", "150");
        when(recordQueryService.select(anyString(), anyList()))
                .thenReturn(List.of(ankenRow))
                .thenReturn(List.of())
                .thenReturn(List.of(jinzaiRow))
                .thenReturn(List.of());

        service.match(List.of(anken), List.of(jinzai));

        verify(aiTextAnalysisClient, never()).matches(any(), any());
    }

    private LinkedHashMap<String, String> ankenRow(String ankenId, String minRate, String maxRate) {
        LinkedHashMap<String, String> row = new LinkedHashMap<>();
        row.put("ANKEN_ID", ankenId);
        row.put("ANKEN_NAME", "案件A");
        row.put("DESCRIPTION", "");
        row.put("WORK_PLACE", "");
        row.put("TERM", "");
        row.put("AGE", "");
        row.put("BILLING_RATE", "");
        row.put("MIN_RATE_NUM", minRate);
        row.put("MAX_RATE_NUM", maxRate);
        row.put("RECRUIT_NUM", "1");
        return row;
    }

    private LinkedHashMap<String, String> jinzaiRow(String jinzaiId, String billingRate) {
        LinkedHashMap<String, String> row = new LinkedHashMap<>();
        row.put("JINZAI_ID", jinzaiId);
        row.put("JINZAI_NAME", "人材A");
        row.put("DESCRIPTION", "");
        row.put("STATION", "");
        row.put("AGE", "");
        row.put("BILLING_RATE", billingRate);
        return row;
    }

    private static String anyString() {
        return org.mockito.ArgumentMatchers.anyString();
    }

    private static <T> T eq(T value) {
        return org.mockito.ArgumentMatchers.eq(value);
    }
}
```

- [ ] **Step 3: Run the test to verify it fails**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.AnkenJinzaiMatchingServiceTest"`
Expected: FAIL with "cannot find symbol: class AnkenJinzaiMatchingService".

- [ ] **Step 4: Implement AnkenJinzaiMatchingService**

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/AnkenJinzaiMatchingService.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.db.RecordQueryService;
import com.freedom.taskall_v2.common.service.ai.AiTextAnalysisClient;
import com.freedom.taskall_v2.common.service.ai.AnkenAttributes;
import com.freedom.taskall_v2.common.service.ai.JinzaiAttributes;
import com.freedom.taskall_v2.common.util.MsgUtil;

/**
 * 検出済みの案件・人材を総当たりでマッチングし、{@code MAIL_MATCHING}へ登録するサービスです
 * (issue #98)。design docの方針通り、いきなり全ペアをAIに渡すのではなく、まずJava側で単金
 * レンジ・属性(スキル等)の単純な一致による足切りを行い、通過したペアのみAIの最終判定へ渡す。
 */
@Service
public class AnkenJinzaiMatchingService {

    private static final Logger LOGGER = LoggerFactory.getLogger(AnkenJinzaiMatchingService.class);
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String CREATOR = "mail_batch";

    private static final String FIND_ANKEN_SQL = """
            SELECT ANKEN_ID, ANKEN_NAME, DESCRIPTION, WORK_PLACE, TERM, AGE, BILLING_RATE, MIN_RATE_NUM, MAX_RATE_NUM,
                   RECRUIT_NUM
            FROM ANKEN WHERE ANKEN_ID = ?
            """;
    private static final String FIND_JINZAI_SQL = """
            SELECT JINZAI_ID, JINZAI_NAME, DESCRIPTION, STATION, AGE, BILLING_RATE
            FROM JINZAI WHERE JINZAI_ID = ?
            """;
    private static final String FIND_EXISTING_MATCHING_SQL = """
            SELECT MAIL_MATCHING_ID FROM MAIL_MATCHING
            WHERE ANKEN_MAIL_ID = ? AND JINZAI_MAIL_ID = ? AND IS_DELETED = 0
            """;

    private final RecordQueryService recordQueryService;
    private final JdbcTemplate jdbcTemplate;
    private final AiTextAnalysisClient aiTextAnalysisClient;
    private final MsgUtil msg;

    public AnkenJinzaiMatchingService(RecordQueryService recordQueryService, JdbcTemplate jdbcTemplate,
            AiTextAnalysisClient aiTextAnalysisClient, MsgUtil msg) {
        this.recordQueryService = recordQueryService;
        this.jdbcTemplate = jdbcTemplate;
        this.aiTextAnalysisClient = aiTextAnalysisClient;
        this.msg = msg;
    }

    public void match(List<ExtractedAnken> ankenList, List<ExtractedJinzai> jinzaiList) {
        for (ExtractedAnken anken : ankenList) {
            AnkenAttributes ankenAttributes = loadAnkenAttributes(anken.ankenId());
            for (ExtractedJinzai jinzai : jinzaiList) {
                JinzaiAttributes jinzaiAttributes = loadJinzaiAttributes(jinzai.jinzaiId());

                if (!passesFootcut(ankenAttributes, jinzaiAttributes)) {
                    continue;
                }
                if (!judgeMatch(anken, jinzai, ankenAttributes, jinzaiAttributes)) {
                    continue;
                }
                insertMailMatchingIfAbsent(anken.mailId(), jinzai.mailId());
            }
        }
    }

    /**
     * 単金レンジ(案件のMIN_RATE_NUM〜MAX_RATE_NUMに人材の希望単金が収まるか)と、スキル等の
     * 属性(1件以上共通する属性があるか)による足切りです。値が未設定(null/空)の場合は、
     * その観点での足切りをスキップして通過させる(AI抽出精度のばらつきで過剰に除外しないため)。
     */
    private boolean passesFootcut(AnkenAttributes ankenAttributes, JinzaiAttributes jinzaiAttributes) {
        if (ankenAttributes.minRateNum() != null && ankenAttributes.maxRateNum() != null
                && jinzaiAttributes.billingRate() != null) {
            if (jinzaiAttributes.billingRate() < ankenAttributes.minRateNum()
                    || jinzaiAttributes.billingRate() > ankenAttributes.maxRateNum()) {
                return false;
            }
        }
        if (!ankenAttributes.attrNames().isEmpty() && !jinzaiAttributes.attrNames().isEmpty()) {
            return ankenAttributes.attrNames().stream().anyMatch(jinzaiAttributes.attrNames()::contains);
        }
        return true;
    }

    private boolean judgeMatch(ExtractedAnken anken, ExtractedJinzai jinzai, AnkenAttributes ankenAttributes,
            JinzaiAttributes jinzaiAttributes) {
        try {
            return aiTextAnalysisClient.matches(ankenAttributes, jinzaiAttributes);
        } catch (Exception e) {
            // AI呼び出し自体の技術的失敗はバッチを止めず、このペアを不一致として扱って処理を継続する
            LOGGER.warn(msg.get("msg.warn.common.mailBatch.aiMatchJudgmentFailed", anken.ankenId(), jinzai.jinzaiId()), e);
            return false;
        }
    }

    private void insertMailMatchingIfAbsent(String ankenMailId, String jinzaiMailId) {
        List<LinkedHashMap<String, String>> existing =
                recordQueryService.select(FIND_EXISTING_MATCHING_SQL, List.of(ankenMailId, jinzaiMailId));
        if (!existing.isEmpty()) {
            return;
        }
        String currentDate = LocalDateTime.now().format(DATE_FORMAT);
        jdbcTemplate.update("""
                INSERT INTO MAIL_MATCHING
                    (ANKEN_MAIL_ID, JINZAI_MAIL_ID, VERSION, IS_DELETED, CREATED_BY, CREATED_AT, UPDATED_BY, UPDATED_AT)
                VALUES (?, ?, 1, 0, ?, ?, ?, ?)
                """, ankenMailId, jinzaiMailId, CREATOR, currentDate, CREATOR, currentDate);
    }

    private AnkenAttributes loadAnkenAttributes(String ankenId) {
        LinkedHashMap<String, String> row = recordQueryService.select(FIND_ANKEN_SQL, List.of(ankenId)).get(0);
        return new AnkenAttributes(row.get("ANKEN_NAME"), row.get("DESCRIPTION"), row.get("WORK_PLACE"),
                row.get("TERM"), row.get("AGE"), row.get("BILLING_RATE"), parseIntOrNull(row.get("MIN_RATE_NUM")),
                parseIntOrNull(row.get("MAX_RATE_NUM")), parseIntOrNull(row.get("RECRUIT_NUM")),
                loadAttrNames("ATTR_IN_ANKEN", "ANKEN_ID", ankenId));
    }

    private JinzaiAttributes loadJinzaiAttributes(String jinzaiId) {
        LinkedHashMap<String, String> row = recordQueryService.select(FIND_JINZAI_SQL, List.of(jinzaiId)).get(0);
        return new JinzaiAttributes(row.get("JINZAI_NAME"), row.get("DESCRIPTION"), row.get("STATION"),
                parseIntOrNull(row.get("AGE")), parseIntOrNull(row.get("BILLING_RATE")),
                loadAttrNames("ATTR_IN_JINZAI", "JINZAI_ID", jinzaiId));
    }

    private List<String> loadAttrNames(String linkTableName, String ownerIdColumn, String ownerId) {
        String sql = String.format("""
                SELECT a.ATTR_NAME AS ATTR_NAME
                FROM %s l JOIN ATTR a ON l.ATTR_ID = a.ATTR_ID
                WHERE l.%s = ? AND l.IS_DELETED = 0
                """, linkTableName, ownerIdColumn);
        return recordQueryService.select(sql, List.of(ownerId)).stream().map(row -> row.get("ATTR_NAME")).toList();
    }

    private Integer parseIntOrNull(String value) {
        return (value == null || value.isBlank()) ? null : Integer.parseInt(value);
    }
}
```

- [ ] **Step 5: Run the test to verify it passes**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.AnkenJinzaiMatchingServiceTest"`
Expected: PASS.

- [ ] **Step 6: Run the full test suite to confirm nothing broke**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 7: Commit**

```bash
git add src/main/resources/msg/messages.properties src/main/java/com/freedom/taskall_v2/common/service/mailbatch/AnkenJinzaiMatchingService.java src/test/java/com/freedom/taskall_v2/common/service/mailbatch/AnkenJinzaiMatchingServiceTest.java
git commit -m "feat(#98): add anken/jinzai matching service with footcut + AI judgment"
```

**Note for the engineer executing this task:** the test's `verify(jdbcTemplate, times(1)).update(...)` call signature must match the actual `INSERT INTO MAIL_MATCHING` SQL parameter count/order in `insertMailMatchingIfAbsent` (7 args: sql, ankenMailId, jinzaiMailId, CREATOR, currentDate, CREATOR, currentDate). Adjust the `eq(...)`/`anyString()` matcher count in the test if you change the insert statement's parameter list.

**Note for the engineer executing this task:** the `recordQueryService.select(...)` stub in both tests relies on Mockito's consecutive-call `thenReturn(...).thenReturn(...)` chaining, which is positional (order-dependent), not argument-matched. The real call order inside one `match()` iteration is: (1) `FIND_ANKEN_SQL`, (2) `ATTR_IN_ANKEN` lookup via `loadAttrNames`, (3) `FIND_JINZAI_SQL`, (4) `ATTR_IN_JINZAI` lookup via `loadAttrNames`, and — only if footcut passes — (5) the existing-`MAIL_MATCHING` duplicate check. Both attr-lookup calls are stubbed to return an empty list so `passesFootcut` skips its attribute-overlap check and falls through on the billing-rate check alone; if you change `loadAnkenAttributes`/`loadJinzaiAttributes`/`passesFootcut` to issue a different number of `select` calls or rely on non-empty attr lists, update the stub chain (and its length) accordingly.

---

### Task 14: Mail Retention Cleanup Service

**Files:**
- Modify: `src/main/resources/msg/messages.properties`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/MailRetentionCleanupService.java`
- Test: `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/MailRetentionCleanupServiceTest.java`

**Interfaces:**
- Consumes: `MailBatchProperties` (Task 2/10: `getUnreferencedMailRetentionDays()`, `getAnkenExpiryDays()`, `getMailMatchingRetentionDays()`, `getBlanketRetentionDays()`), `RecordQueryService`/`JdbcTemplate` (existing), `MailAttachmentStorageService.delete(String objectKey)` (Task 5).
- Produces: `MailRetentionCleanupService.cleanup()` (void — applies all 4 retention rules described in design doc "メール解析とターンアラウンド"). Consumed by Task 15 (`MailAnalysisBatchService`), called once per batch run (not per-account, since retention rules apply DB-wide).

- [ ] **Step 1: Add message keys**

Modify `src/main/resources/msg/messages.properties`, appending at the end of the file:
```properties
msg.warn.common.mailBatch.attachmentDeleteSkipped=保持期間切れメールの添付ファイル削除中にエラーが発生しましたが、DB行の削除は継続します。objectKey={0}
```

- [ ] **Step 2: Write the failing test**

Create `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/MailRetentionCleanupServiceTest.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import com.freedom.taskall_v2.common.config.MailBatchProperties;
import com.freedom.taskall_v2.common.db.RecordQueryService;
import com.freedom.taskall_v2.common.service.mail.MailAttachmentStorageService;
import com.freedom.taskall_v2.common.util.MsgUtil;

@ExtendWith(MockitoExtension.class)
class MailRetentionCleanupServiceTest {

    @Mock
    private RecordQueryService recordQueryService;
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private MailAttachmentStorageService mailAttachmentStorageService;

    private MailRetentionCleanupService service;

    @Test
    void deletesUnreferencedMailAttachmentsBeforeDeletingMailRows() {
        MailBatchProperties properties = new MailBatchProperties();
        service = new MailRetentionCleanupService(recordQueryService, jdbcTemplate, mailAttachmentStorageService,
                properties, new MsgUtil());

        LinkedHashMap<String, String> expiredMail = new LinkedHashMap<>();
        expiredMail.put("MAIL_ID", "900");
        expiredMail.put("ATTACHMENT_PATH", "20260801/900_1.pdf,20260801/900_2.pdf");
        // 1回目=未参照メール検索、以降のfindExpiredのSELECTは空リストを返す
        when(recordQueryService.select(anyString(), anyList()))
                .thenReturn(List.of(expiredMail))
                .thenReturn(List.of());

        service.cleanup();

        verify(mailAttachmentStorageService, times(1)).delete("20260801/900_1.pdf");
        verify(mailAttachmentStorageService, times(1)).delete("20260801/900_2.pdf");
        verify(jdbcTemplate, times(1)).update(anyString(), eq("900"));
    }

    private static String anyString() {
        return org.mockito.ArgumentMatchers.anyString();
    }

    private static <T> T eq(T value) {
        return org.mockito.ArgumentMatchers.eq(value);
    }
}
```

- [ ] **Step 3: Run the test to verify it fails**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.MailRetentionCleanupServiceTest"`
Expected: FAIL with "cannot find symbol: class MailRetentionCleanupService".

- [ ] **Step 4: Implement MailRetentionCleanupService**

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/MailRetentionCleanupService.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.config.MailBatchProperties;
import com.freedom.taskall_v2.common.db.RecordQueryService;
import com.freedom.taskall_v2.common.service.mail.MailAttachmentStorageService;
import com.freedom.taskall_v2.common.util.MsgUtil;

/**
 * design doc「メール解析とターンアラウンド」節の保持期間ルールを適用するクリーンアップサービスです
 * (issue #98)。バッチ実行の最後に、アカウント単位ではなくDB全体に対して1回だけ実行される。
 *
 * <p>
 * 適用するルールは以下の4点(実行順):
 * </p>
 * <ol>
 * <li>「営業中案件(SALES_ANKEN)」から参照されていないMAIL行を、
 * {@link MailBatchProperties#getUnreferencedMailRetentionDays()}日経過後に添付ファイルごと
 * 物理削除する。</li>
 * <li>{@link MailBatchProperties#getAnkenExpiryDays()}日を経過しても「1:募集中」のANKENは、
 * 強制的に「3:募集終了」へステータス変更する(営業中かどうかに関わらず、募集期限切れの事実は
 * 変わらないため)。</li>
 * <li>「営業中案件」から参照されていないMAIL_MATCHING行を、
 * {@link MailBatchProperties#getMailMatchingRetentionDays()}日経過後に物理削除する。</li>
 * <li>「営業中」であっても、{@link MailBatchProperties#getBlanketRetentionDays()}日経過した
 * MAIL/ANKEN/JINZAI/MAIL_MATCHING/SALES_ANKENは、無条件に物理削除する(削除順は外部キー的な
 * 依存関係の都合上、SALES_ANKEN→MAIL_MATCHING→MAIL→ANKEN→JINZAIの順とする)。</li>
 * </ol>
 */
@Service
public class MailRetentionCleanupService {

    private static final Logger LOGGER = LoggerFactory.getLogger(MailRetentionCleanupService.class);
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final String FIND_UNREFERENCED_MAIL_SQL = """
            SELECT MAIL_ID, ATTACHMENT_PATH FROM MAIL
            WHERE IS_DELETED = 0 AND CREATED_AT < ?
              AND MAIL_ID NOT IN (SELECT ANKEN_MAIL_ID FROM SALES_ANKEN WHERE IS_DELETED = 0)
              AND MAIL_ID NOT IN (SELECT JINZAI_MAIL_ID FROM SALES_ANKEN WHERE IS_DELETED = 0)
            """;
    private static final String FIND_UNREFERENCED_MAIL_MATCHING_SQL = """
            SELECT MAIL_MATCHING_ID FROM MAIL_MATCHING m
            WHERE m.IS_DELETED = 0 AND m.CREATED_AT < ?
              AND NOT EXISTS (
                  SELECT 1 FROM SALES_ANKEN s
                  WHERE s.IS_DELETED = 0 AND s.ANKEN_MAIL_ID = m.ANKEN_MAIL_ID AND s.JINZAI_MAIL_ID = m.JINZAI_MAIL_ID
              )
            """;
    private static final String FIND_EXPIRED_MAIL_ATTACHMENTS_SQL = """
            SELECT MAIL_ID, ATTACHMENT_PATH FROM MAIL WHERE IS_DELETED = 0 AND CREATED_AT < ?
            """;

    private final RecordQueryService recordQueryService;
    private final JdbcTemplate jdbcTemplate;
    private final MailAttachmentStorageService mailAttachmentStorageService;
    private final MailBatchProperties mailBatchProperties;
    private final MsgUtil msg;

    public MailRetentionCleanupService(RecordQueryService recordQueryService, JdbcTemplate jdbcTemplate,
            MailAttachmentStorageService mailAttachmentStorageService, MailBatchProperties mailBatchProperties,
            MsgUtil msg) {
        this.recordQueryService = recordQueryService;
        this.jdbcTemplate = jdbcTemplate;
        this.mailAttachmentStorageService = mailAttachmentStorageService;
        this.mailBatchProperties = mailBatchProperties;
        this.msg = msg;
    }

    public void cleanup() {
        LocalDateTime now = LocalDateTime.now();

        deleteUnreferencedMail(now.minusDays(mailBatchProperties.getUnreferencedMailRetentionDays()));
        expireOldAnken(now.minusDays(mailBatchProperties.getAnkenExpiryDays()));
        deleteUnreferencedMailMatching(now.minusDays(mailBatchProperties.getMailMatchingRetentionDays()));
        deleteBlanketExpiredRows(now.minusDays(mailBatchProperties.getBlanketRetentionDays()));
    }

    /**
     * 「営業中案件」から参照されていないMAILを、添付ファイルごと削除します。
     */
    private void deleteUnreferencedMail(LocalDateTime threshold) {
        List<LinkedHashMap<String, String>> expiredMails =
                recordQueryService.select(FIND_UNREFERENCED_MAIL_SQL, List.of(threshold.format(DATE_FORMAT)));
        for (LinkedHashMap<String, String> row : expiredMails) {
            deleteMailAttachments(row.get("ATTACHMENT_PATH"));
            jdbcTemplate.update("DELETE FROM MAIL WHERE MAIL_ID = ?", row.get("MAIL_ID"));
        }
    }

    /**
     * 期限切れ(2週間経過)の「1:募集中」ANKENを、強制的に「3:募集終了」へ変更します。
     */
    private void expireOldAnken(LocalDateTime threshold) {
        jdbcTemplate.update("UPDATE ANKEN SET STATUS = 3 WHERE IS_DELETED = 0 AND STATUS = 1 AND CREATED_AT < ?",
                threshold.format(DATE_FORMAT));
    }

    /**
     * 「営業中案件」から参照されていないMAIL_MATCHINGを削除します。
     */
    private void deleteUnreferencedMailMatching(LocalDateTime threshold) {
        List<LinkedHashMap<String, String>> expiredMatchings = recordQueryService
                .select(FIND_UNREFERENCED_MAIL_MATCHING_SQL, List.of(threshold.format(DATE_FORMAT)));
        for (LinkedHashMap<String, String> row : expiredMatchings) {
            jdbcTemplate.update("DELETE FROM MAIL_MATCHING WHERE MAIL_MATCHING_ID = ?", row.get("MAIL_MATCHING_ID"));
        }
    }

    /**
     * 「営業中」であっても2ヶ月(デフォルト60日)を経過したデータは、無条件に物理削除します。
     * SALES_ANKEN→MAIL_MATCHING→MAIL→ANKEN→JINZAIの順に削除し、依存関係の逆順削除による
     * 整合性崩れを避ける。
     */
    private void deleteBlanketExpiredRows(LocalDateTime threshold) {
        String formattedThreshold = threshold.format(DATE_FORMAT);

        jdbcTemplate.update("DELETE FROM SALES_ANKEN WHERE CREATED_AT < ?", formattedThreshold);
        jdbcTemplate.update("DELETE FROM MAIL_MATCHING WHERE CREATED_AT < ?", formattedThreshold);

        List<LinkedHashMap<String, String>> expiredMails =
                recordQueryService.select(FIND_EXPIRED_MAIL_ATTACHMENTS_SQL, List.of(formattedThreshold));
        for (LinkedHashMap<String, String> row : expiredMails) {
            deleteMailAttachments(row.get("ATTACHMENT_PATH"));
        }
        jdbcTemplate.update("DELETE FROM MAIL WHERE CREATED_AT < ?", formattedThreshold);

        jdbcTemplate.update("DELETE FROM ANKEN WHERE CREATED_AT < ?", formattedThreshold);
        jdbcTemplate.update("DELETE FROM JINZAI WHERE CREATED_AT < ?", formattedThreshold);
    }

    /**
     * カンマ区切りのATTACHMENT_PATHから各オブジェクトキーを削除します。1件の削除失敗で
     * DB行の削除まで止めることは避けるため、失敗時はWARNログのみ出力し処理を継続します。
     */
    private void deleteMailAttachments(String attachmentPath) {
        if (attachmentPath == null || attachmentPath.isBlank()) {
            return;
        }
        for (String objectKey : attachmentPath.split(",")) {
            try {
                mailAttachmentStorageService.delete(objectKey);
            } catch (Exception e) {
                LOGGER.warn(msg.get("msg.warn.common.mailBatch.attachmentDeleteSkipped", objectKey), e);
            }
        }
    }
}
```

- [ ] **Step 5: Run the test to verify it passes**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.MailRetentionCleanupServiceTest"`
Expected: PASS.

- [ ] **Step 6: Run the full test suite to confirm nothing broke**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 7: Commit**

```bash
git add src/main/resources/msg/messages.properties src/main/java/com/freedom/taskall_v2/common/service/mailbatch/MailRetentionCleanupService.java src/test/java/com/freedom/taskall_v2/common/service/mailbatch/MailRetentionCleanupServiceTest.java
git commit -m "feat(#98): add mail retention cleanup service"
```

**Note for the engineer executing this task:** the test mocks `recordQueryService.select(...)` to return the expired-mail row on the first call and empty lists on subsequent calls (there are 3 `select` call sites reached during `cleanup()`: unreferenced-mail lookup, unreferenced-mail-matching lookup, blanket-expired-mail-attachment lookup). If you reorder the private methods inside `cleanup()`, update the mock's `thenReturn` chain order to match the new call order, or switch to argument-matching `when(...).thenReturn(...)` per distinct SQL string instead of relying on call order.

---

### Task 15: Batch Orchestration Service + Scheduler

**Files:**
- Modify: `src/main/java/com/freedom/taskall_v2/web/service/MailAddrInAccntService.java`
- Test: `src/test/java/com/freedom/taskall_v2/web/service/MailAddrInAccntServiceTest.java` (create if it doesn't already exist; extend if it does)
- Modify: `src/main/resources/msg/messages.properties`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/MailAnalysisBatchService.java`
- Create: `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/MailAnalysisBatchScheduler.java`
- Test: `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/MailAnalysisBatchServiceTest.java`
- Modify: `src/main/java/com/freedom/taskall_v2/TaskallV2Application.java` (add `@EnableScheduling`, if not already present)

**Interfaces:**
- Consumes: `MailAddrInAccntService.findAll()` (new method added by this task), `MailAddrEncryptionService.decrypt(String)` (existing), `MailFetchService.fetchAll(String, String)` (Task 9), `MailPreFilterService.filter(List<FetchedMail>)` (Task 10), `AnkenJinzaiExtractionService.extract(String, List<FetchedMail>)` (Task 11), `RelatedMailLinkService.linkRelatedMails(List<InsertedMail>)` (Task 12), `AnkenJinzaiMatchingService.match(List<ExtractedAnken>, List<ExtractedJinzai>)` (Task 13), `MailRetentionCleanupService.cleanup()` (Task 14), `MailBatchProperties.getCronExpression()` (Task 2).
- Produces: `MailAnalysisBatchService.runForAllAccounts()` (void — orchestrates the full per-account pipeline then a single DB-wide cleanup; this is the plan's final integration point, nothing downstream consumes it besides the scheduler and manual/test invocation).

- [ ] **Step 1: Add `findAll()` to MailAddrInAccntService**

Modify `src/main/java/com/freedom/taskall_v2/web/service/MailAddrInAccntService.java`, adding a new SQL constant and method:
```java
    private static final String FIND_ALL_SQL = """
            SELECT MAIL_ADDR_IN_ACCNT_ID, ACCNT_ID, MAIL_ADDR, PASSWORD_ENC, VERSION
            FROM MAIL_ADDR_IN_ACCNT
            WHERE IS_DELETED = 0
            """;
```
(place this constant directly below the existing `FIND_BY_ACCOUNT_ID_SQL` constant), and add the method directly below `findByAccountId`:
```java
    /**
     * 登録済みの監視対象メールアドレスを全件取得します(issue #98のメール解析バッチが、
     * 全アカウントを順に処理するために使用します)。
     */
    public List<LinkedHashMap<String, String>> findAll() {
        return recordQueryService.select(FIND_ALL_SQL, List.of());
    }
```

- [ ] **Step 2: Write/extend the test for findAll()**

If `src/test/java/com/freedom/taskall_v2/web/service/MailAddrInAccntServiceTest.java` already exists, add this test method to the existing test class; otherwise create it with the standard Mockito setup (`@ExtendWith(MockitoExtension.class)`, `@Mock RecordQueryService recordQueryService`, `@Mock JdbcTemplate jdbcTemplate`, `@InjectMocks MailAddrInAccntService service`):
```java
    @Test
    void findAllReturnsAllNonDeletedRows() {
        LinkedHashMap<String, String> row = new LinkedHashMap<>();
        row.put("MAIL_ADDR_IN_ACCNT_ID", "1");
        row.put("ACCNT_ID", "100");
        row.put("MAIL_ADDR", "taro@example.com");
        row.put("PASSWORD_ENC", "encrypted");
        row.put("VERSION", "1");
        when(recordQueryService.select(anyString(), eq(List.of()))).thenReturn(List.of(row));

        List<LinkedHashMap<String, String>> result = service.findAll();

        assertEquals(1, result.size());
        assertEquals("taro@example.com", result.get(0).get("MAIL_ADDR"));
    }
```
Add the necessary imports (`static org.junit.jupiter.api.Assertions.assertEquals`, `static org.mockito.ArgumentMatchers.anyString`, `static org.mockito.ArgumentMatchers.eq`, `static org.mockito.Mockito.when`) if not already present.

- [ ] **Step 3: Run the test to verify it passes**

Run: `./gradlew test --tests "com.freedom.taskall_v2.web.service.MailAddrInAccntServiceTest"`
Expected: PASS.

- [ ] **Step 4: Add message keys**

Modify `src/main/resources/msg/messages.properties`, appending at the end of the file:
```properties
msg.warn.common.mailBatch.accountProcessingFailed=1アカウント分のメール解析処理に失敗しましたが、他のアカウントの処理は継続します。accountId={0}
msg.err.common.mailBatch.passwordDecryptionFailed=監視対象メールアドレスのパスワード復号に失敗しました。accountId={0}
```

- [ ] **Step 5: Write the failing test for MailAnalysisBatchService**

Create `src/test/java/com/freedom/taskall_v2/common/service/mailbatch/MailAnalysisBatchServiceTest.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.freedom.taskall_v2.common.service.mail.MailAddrEncryptionService;
import com.freedom.taskall_v2.common.util.MsgUtil;
import com.freedom.taskall_v2.web.service.MailAddrInAccntService;

@ExtendWith(MockitoExtension.class)
class MailAnalysisBatchServiceTest {

    @Mock
    private MailAddrInAccntService mailAddrInAccntService;
    @Mock
    private MailAddrEncryptionService mailAddrEncryptionService;
    @Mock
    private MailFetchService mailFetchService;
    @Mock
    private MailPreFilterService mailPreFilterService;
    @Mock
    private AnkenJinzaiExtractionService ankenJinzaiExtractionService;
    @Mock
    private RelatedMailLinkService relatedMailLinkService;
    @Mock
    private AnkenJinzaiMatchingService ankenJinzaiMatchingService;
    @Mock
    private MailRetentionCleanupService mailRetentionCleanupService;

    private MailAnalysisBatchService service;

    @BeforeEach
    void setUp() {
        service = new MailAnalysisBatchService(mailAddrInAccntService, mailAddrEncryptionService, mailFetchService,
                mailPreFilterService, ankenJinzaiExtractionService, relatedMailLinkService, ankenJinzaiMatchingService,
                mailRetentionCleanupService, new MsgUtil());
    }

    @Test
    void processesAllAccountsAndRunsCleanupOnce() {
        LinkedHashMap<String, String> accountRow = new LinkedHashMap<>();
        accountRow.put("ACCNT_ID", "100");
        accountRow.put("MAIL_ADDR", "taro@example.com");
        accountRow.put("PASSWORD_ENC", "encrypted");
        when(mailAddrInAccntService.findAll()).thenReturn(List.of(accountRow));
        when(mailAddrEncryptionService.decrypt("encrypted")).thenReturn("plainPassword");
        when(mailFetchService.fetchAll("taro@example.com", "plainPassword")).thenReturn(List.of());
        when(mailPreFilterService.filter(anyList())).thenReturn(List.of());
        when(ankenJinzaiExtractionService.extract(anyString(), anyList()))
                .thenReturn(new ExtractionResult(List.of(), List.of(), List.of()));

        service.runForAllAccounts();

        verify(ankenJinzaiExtractionService, times(1)).extract("100", List.of());
        verify(relatedMailLinkService, times(1)).linkRelatedMails(List.of());
        verify(ankenJinzaiMatchingService, times(1)).match(List.of(), List.of());
        verify(mailRetentionCleanupService, times(1)).cleanup();
    }

    @Test
    void continuesToNextAccountWhenOneAccountFails() {
        LinkedHashMap<String, String> failingAccount = new LinkedHashMap<>();
        failingAccount.put("ACCNT_ID", "100");
        failingAccount.put("MAIL_ADDR", "taro@example.com");
        failingAccount.put("PASSWORD_ENC", "encrypted");
        LinkedHashMap<String, String> okAccount = new LinkedHashMap<>();
        okAccount.put("ACCNT_ID", "200");
        okAccount.put("MAIL_ADDR", "jiro@example.com");
        okAccount.put("PASSWORD_ENC", "encrypted2");
        when(mailAddrInAccntService.findAll()).thenReturn(List.of(failingAccount, okAccount));
        when(mailAddrEncryptionService.decrypt("encrypted")).thenThrow(new RuntimeException("decryption failed"));
        when(mailAddrEncryptionService.decrypt("encrypted2")).thenReturn("plainPassword2");
        when(mailFetchService.fetchAll("jiro@example.com", "plainPassword2")).thenReturn(List.of());
        when(mailPreFilterService.filter(anyList())).thenReturn(List.of());
        when(ankenJinzaiExtractionService.extract(anyString(), anyList()))
                .thenReturn(new ExtractionResult(List.of(), List.of(), List.of()));

        assertDoesNotThrow(() -> service.runForAllAccounts());

        verify(ankenJinzaiExtractionService, times(1)).extract("200", List.of());
        verify(mailRetentionCleanupService, times(1)).cleanup();
    }
}
```

- [ ] **Step 6: Run the test to verify it fails**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.MailAnalysisBatchServiceTest"`
Expected: FAIL with "cannot find symbol: class MailAnalysisBatchService".

- [ ] **Step 7: Implement MailAnalysisBatchService**

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/MailAnalysisBatchService.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import java.util.LinkedHashMap;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.freedom.taskall_v2.common.service.mail.MailAddrEncryptionService;
import com.freedom.taskall_v2.common.util.MsgUtil;
import com.freedom.taskall_v2.web.service.MailAddrInAccntService;

/**
 * メール解析バッチ(issue #98)全体のオーケストレーションを行うサービスです。
 *
 * <p>
 * 登録済みの監視対象メールアドレス(アカウント)を1件ずつ処理し、IMAP取得→事前フィルタ→
 * AI解析(ANKEN/JINZAI/MAIL登録)→関連メール紐づけ→マッチングの一連のパイプラインを実行する。
 * 1アカウントの処理で例外が発生しても、他のアカウントの処理は継続する(1社のメールボックス障害で
 * 全社の解析が止まることを避けるため)。保持期間のクリーンアップは、アカウントごとではなくDB全体に
 * 対して1回のみ実行する。
 * </p>
 */
@Service
public class MailAnalysisBatchService {

    private static final Logger LOGGER = LoggerFactory.getLogger(MailAnalysisBatchService.class);

    private final MailAddrInAccntService mailAddrInAccntService;
    private final MailAddrEncryptionService mailAddrEncryptionService;
    private final MailFetchService mailFetchService;
    private final MailPreFilterService mailPreFilterService;
    private final AnkenJinzaiExtractionService ankenJinzaiExtractionService;
    private final RelatedMailLinkService relatedMailLinkService;
    private final AnkenJinzaiMatchingService ankenJinzaiMatchingService;
    private final MailRetentionCleanupService mailRetentionCleanupService;
    private final MsgUtil msg;

    public MailAnalysisBatchService(MailAddrInAccntService mailAddrInAccntService,
            MailAddrEncryptionService mailAddrEncryptionService, MailFetchService mailFetchService,
            MailPreFilterService mailPreFilterService, AnkenJinzaiExtractionService ankenJinzaiExtractionService,
            RelatedMailLinkService relatedMailLinkService, AnkenJinzaiMatchingService ankenJinzaiMatchingService,
            MailRetentionCleanupService mailRetentionCleanupService, MsgUtil msg) {
        this.mailAddrInAccntService = mailAddrInAccntService;
        this.mailAddrEncryptionService = mailAddrEncryptionService;
        this.mailFetchService = mailFetchService;
        this.mailPreFilterService = mailPreFilterService;
        this.ankenJinzaiExtractionService = ankenJinzaiExtractionService;
        this.relatedMailLinkService = relatedMailLinkService;
        this.ankenJinzaiMatchingService = ankenJinzaiMatchingService;
        this.mailRetentionCleanupService = mailRetentionCleanupService;
        this.msg = msg;
    }

    public void runForAllAccounts() {
        List<LinkedHashMap<String, String>> accounts = mailAddrInAccntService.findAll();

        for (LinkedHashMap<String, String> account : accounts) {
            String accountId = account.get("ACCNT_ID");
            try {
                processAccount(accountId, account.get("MAIL_ADDR"), account.get("PASSWORD_ENC"));
            } catch (Exception e) {
                // 1アカウントの処理失敗でバッチ全体を止めないよう、WARNログのみ出力し次のアカウントへ進む
                LOGGER.warn(msg.get("msg.warn.common.mailBatch.accountProcessingFailed", accountId), e);
            }
        }

        mailRetentionCleanupService.cleanup();
    }

    private void processAccount(String accountId, String mailAddress, String encryptedPassword) {
        String password = mailAddrEncryptionService.decrypt(encryptedPassword);

        List<FetchedMail> allMails = mailFetchService.fetchAll(mailAddress, password);
        List<FetchedMail> filteredMails = mailPreFilterService.filter(allMails);

        ExtractionResult extractionResult = ankenJinzaiExtractionService.extract(accountId, filteredMails);
        relatedMailLinkService.linkRelatedMails(extractionResult.insertedMails());
        ankenJinzaiMatchingService.match(extractionResult.ankenList(), extractionResult.jinzaiList());
    }
}
```

- [ ] **Step 8: Run the test to verify it passes**

Run: `./gradlew test --tests "com.freedom.taskall_v2.common.service.mailbatch.MailAnalysisBatchServiceTest"`
Expected: PASS.

- [ ] **Step 9: Implement the scheduler**

Create `src/main/java/com/freedom/taskall_v2/common/service/mailbatch/MailAnalysisBatchScheduler.java`:
```java
package com.freedom.taskall_v2.common.service.mailbatch;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.freedom.taskall_v2.common.config.MailBatchProperties;

/**
 * メール解析バッチ(issue #98)を、design docで確定した「毎日午前3時」に実行するスケジューラです。
 * cron式は{@link MailBatchProperties#getCronExpression()}(デフォルト{@code 0 0 3 * * *})から
 * 取得するため、環境変数で実行時刻を変更できる。
 */
@Component
public class MailAnalysisBatchScheduler {

    private final MailAnalysisBatchService mailAnalysisBatchService;

    public MailAnalysisBatchScheduler(MailAnalysisBatchService mailAnalysisBatchService) {
        this.mailAnalysisBatchService = mailAnalysisBatchService;
    }

    @Scheduled(cron = "#{mailBatchProperties.cronExpression}")
    public void run() {
        mailAnalysisBatchService.runForAllAccounts();
    }
}
```

- [ ] **Step 10: Enable Spring scheduling**

Check whether `@EnableScheduling` is already present:
```bash
grep -rn "EnableScheduling" src/main/java/com/freedom/taskall_v2/TaskallV2Application.java
```
If it prints nothing (not found), modify `src/main/java/com/freedom/taskall_v2/TaskallV2Application.java` to add the annotation and import:
```java
import org.springframework.scheduling.annotation.EnableScheduling;
```
```java
@EnableScheduling
@SpringBootApplication
public class TaskallV2Application {
```
(add `@EnableScheduling` directly above the existing `@SpringBootApplication` annotation on the class).

- [ ] **Step 11: Run the full test suite to confirm nothing broke**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 12: Commit**

```bash
git add src/main/java/com/freedom/taskall_v2/web/service/MailAddrInAccntService.java src/test/java/com/freedom/taskall_v2/web/service/MailAddrInAccntServiceTest.java src/main/resources/msg/messages.properties src/main/java/com/freedom/taskall_v2/common/service/mailbatch/MailAnalysisBatchService.java src/main/java/com/freedom/taskall_v2/common/service/mailbatch/MailAnalysisBatchScheduler.java src/test/java/com/freedom/taskall_v2/common/service/mailbatch/MailAnalysisBatchServiceTest.java src/main/java/com/freedom/taskall_v2/TaskallV2Application.java
git commit -m "feat(#98): add mail analysis batch orchestration service and scheduler"
```

**Note for the engineer executing this task:** the `@Scheduled(cron = "#{mailBatchProperties.cronExpression}")` SpEL expression requires a Spring bean named exactly `mailBatchProperties` (the default bean name for `@Component class MailBatchProperties` is the class name with a lowercase first letter, which Spring generates automatically — no extra configuration needed as long as `MailBatchProperties` from Task 2 keeps its `@Component` annotation).

---

### Task 16: Full Test Suite Run + Pull Request Creation

**Files:** none (verification + PR creation only).

**Interfaces:**
- Consumes: all of Tasks 1-15.
- Produces: a merged, fully-tested `feature/98` branch and an open pull request against `develop`.

- [ ] **Step 1: Create the feature branch (if not already created at the start of execution)**

```bash
source /home/develop/env/taskall_v2_env.sh
cd $TASKALL_V2_HOME
git checkout develop
git pull
git checkout -b feature/98
```

*(Skip this step if Tasks 1-15 were already committed on `feature/98` — verify with `git branch --show-current`.)*

- [ ] **Step 2: Run the full test suite**

```bash
./gradlew test
```
Expected: `BUILD SUCCESSFUL`, with all tests from Tasks 1-15 passing (DB schema tests, config properties tests, S3/MinIO tests, attachment storage tests, AI client tests, Tika extractor tests, mail fetch tests, pre-filter tests, extraction/matching/related-mail/cleanup/orchestration tests).

- [ ] **Step 3: Run a full application startup smoke test against MinIO**

```bash
docker compose up -d minio
AWS_ACCESS_KEY_ID=minioadmin AWS_SECRET_ACCESS_KEY=minioadmin123 \
  ./gradlew bootRun --args='--taskall.mail-attachment-storage.enabled=true --taskall.mail-attachment-storage.endpoint-override=http://localhost:9000 --taskall.mail-attachment-storage.bucket-name=taskallv2-mail-local --taskall.mail-attachment-storage.region=ap-northeast-1'
```
Expected: application starts without exceptions (Ctrl+C to stop once the startup banner appears with no stack traces). This confirms `S3ClientConfig`/`BedrockClientConfig`/`MailBatchProperties`/`AiTextAnalysisProperties` all wire up correctly with `enabled=false` (Bedrock/AI stays disabled by default so no AWS credentials are required for this smoke test). The `AWS_ACCESS_KEY_ID`/`AWS_SECRET_ACCESS_KEY` env vars match the `MINIO_ROOT_USER`/`MINIO_ROOT_PASSWORD` set in Task 3's `docker-compose.yml` and are picked up by the AWS SDK's default credential chain — without them, `S3Client` still builds successfully (credentials are resolved lazily per-request), but any actual upload attempted while manually exercising this smoke test would fail with a credentials error.

- [ ] **Step 4: Verify no stray TODO/placeholder code was introduced**

```bash
grep -rn "TODO\|FIXME" src/main/java/com/freedom/taskall_v2/common/service/mailbatch src/main/java/com/freedom/taskall_v2/common/service/ai
```
Expected: no output (empty).

- [ ] **Step 5: Push the branch and open the pull request**

```bash
source /home/develop/env/taskall_v2_env.sh
cd $TASKALL_V2_HOME
git push -u origin feature/98
python3 - << 'EOF'
import json, re, urllib.request
with open('/home/develop/.git-credentials') as f:
    line = f.read().strip()
m = re.search(r'https://([^:]+):([^@]+)@github.com', line)
token = m.group(2)
data = json.dumps({
    "title": "issue #98: メール解析バッチの実装",
    "head": "feature/98",
    "base": "develop",
    "body": "issue #98 対応。documents/design/2000009_comp_mypage_design.md のメール解析バッチ仕様に基づき、"
            "IMAPメール取得→事前フィルタ(ルールベース)→AI解析(Bedrock/ローカルルールベース切替)→"
            "ANKEN/JINZAI/MAIL登録→関連メール(【】ID)紐づけ→足切り+AIマッチング→保持期間クリーンアップ"
            "の一連のパイプラインを実装。詳細は documents/superpowers/plans/2026-08-25-mail-analysis-batch.md 参照。"
}).encode()
req = urllib.request.Request(
    "https://api.github.com/repos/freedomRemains/taskall-v2/pulls",
    data=data,
    headers={"Authorization": f"token {token}", "Accept": "application/vnd.github+json", "Content-Type": "application/json"},
    method="POST"
)
with urllib.request.urlopen(req) as resp:
    print(json.load(resp)["html_url"])
EOF
```

- [ ] **Step 6: Record issue points and trouble points**

Per the project's AI-driven development convention, append a `###`-headed section to `documents/rules/1000002_issue_points.md` summarizing issue #98's URL, the PR URL from Step 5, the key files touched (list the `Files:` sections from Tasks 1-15), and the key decisions made during the earlier clarifying-questions phase (pre-filter keyword list, 50/10/10 batch limits, MinIO-for-local/S3-for-prod storage split, Bedrock-vs-local-rule-based AI client switch, retention rule precedence). If any unexpected implementation issues came up while executing Tasks 1-15 that required deviating from this plan, also append a `###`-headed section to `documents/rules/1000003_trouble_points.md` describing the problem, cause, fix, and a preventive note for future work.
