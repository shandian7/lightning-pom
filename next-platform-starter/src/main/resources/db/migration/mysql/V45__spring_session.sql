-- V45: the operator session moves from the container's memory into the shared database (A-8).
--
-- A cluster deployment behind a load balancer that does not pin a browser to one instance needs a request that
-- lands on a second instance to find the session the first one created. Spring Session JDBC stores each session
-- as a row (SPRING_SESSION) plus one row per attribute (SPRING_SESSION_ATTRIBUTES), and Boot's
-- JdbcSessionAutoConfiguration reads and writes it through the datasource every other store already uses.
--
-- The schema is a Flyway migration, not spring.session.jdbc.initialize-schema=always. The initializer would run
-- Boot's own script at startup as the runtime account, and db/deploy/mysql-privileges.sql gives that account row
-- DML only - a deployment that had to grant it CREATE/ALTER to keep this table in sync would have handed its
-- runtime account the one privilege that file withholds. Flyway runs on the migration connection, so the two
-- promises stay separate.
--
-- The two tables and their indexes are Spring Session 4.1.1's own schema-mysql.sql, column for column, with this
-- tree's formatting and engine clause. They are deliberately not tenant-keyed: a session exists before a tenant
-- is chosen, and the tenant it is standing in is the operator_session registry row's column, moved by an UPDATE
-- when the operator switches - not a property of this store.
--
-- PRINCIPAL_NAME is filled by Spring Session's PrincipalNameIndexResolver from the authenticated principal's
-- name. The control plane's Principal implements java.security.Principal and answers its id (36 characters), not
-- the record's toString, so the VARCHAR(100) the framework declares is not a truncation risk (a MySQL too-long
-- value would refuse the session save and turn every sign-in into a 500).
--
-- The foreign key with ON DELETE CASCADE is what removes a session's attribute rows: the repository's delete
-- statement names only the parent row, so logout, eviction and the expiry cleanup all rely on the engine for the
-- children. Its child column is the primary key's leftmost column, so it creates no index the framework does not
-- already name.

CREATE TABLE SPRING_SESSION (
    PRIMARY_ID CHAR(36) NOT NULL,
    SESSION_ID CHAR(36) NOT NULL,
    CREATION_TIME BIGINT NOT NULL,
    LAST_ACCESS_TIME BIGINT NOT NULL,
    MAX_INACTIVE_INTERVAL INT NOT NULL,
    EXPIRY_TIME BIGINT NOT NULL,
    PRINCIPAL_NAME VARCHAR(100),
    CONSTRAINT SPRING_SESSION_PK PRIMARY KEY (PRIMARY_ID)
) ENGINE = InnoDB;

CREATE UNIQUE INDEX SPRING_SESSION_IX1 ON SPRING_SESSION (SESSION_ID);
CREATE INDEX SPRING_SESSION_IX2 ON SPRING_SESSION (EXPIRY_TIME);
CREATE INDEX SPRING_SESSION_IX3 ON SPRING_SESSION (PRINCIPAL_NAME);

CREATE TABLE SPRING_SESSION_ATTRIBUTES (
    SESSION_PRIMARY_ID CHAR(36) NOT NULL,
    ATTRIBUTE_NAME VARCHAR(200) NOT NULL,
    ATTRIBUTE_BYTES BLOB NOT NULL,
    CONSTRAINT SPRING_SESSION_ATTRIBUTES_PK PRIMARY KEY (SESSION_PRIMARY_ID, ATTRIBUTE_NAME),
    CONSTRAINT SPRING_SESSION_ATTRIBUTES_FK FOREIGN KEY (SESSION_PRIMARY_ID)
        REFERENCES SPRING_SESSION (PRIMARY_ID) ON DELETE CASCADE
) ENGINE = InnoDB;
