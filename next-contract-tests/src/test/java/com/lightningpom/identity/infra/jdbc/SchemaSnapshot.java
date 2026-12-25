/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.identity.infra.jdbc;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;

/**
 * Captures a deterministic, normalized schema snapshot from a database that was migrated from zero to the
 * latest migration.
 *
 * <p>The snapshot is the runtime counterpart of {@link SchemaParityTest}: the parity test compares what the
 * migration text says, while this helper reads what each engine actually built - tables, columns with their
 * normalized type/nullability/default/generated shape, indexes, primary keys, unique rules, foreign keys and
 * check constraints. Each dialect keeps its own committed golden file because engines spell types, casts and
 * implicit objects differently; any drift inside a dialect fails its test until the snapshot is regenerated on
 * purpose with {@code -Dlightningpom.schema.write=true}.
 */
public final class SchemaSnapshot {

    private static final String WRITE_PROPERTY = "lightningpom.schema.write";

    private static final int TABLES_FLOOR = 110;
    private static final int COLUMNS_FLOOR = 1000;
    private static final int INDEXES_FLOOR = 150;
    private static final int FOREIGN_KEYS_FLOOR = 80;
    private static final int CHECKS_FLOOR = 150;

    private static final Pattern MYSQL_ESCAPED_LITERAL = Pattern.compile("_utf8mb4\\\\?'");
    private static final Pattern PG_CAST =
            Pattern.compile("::(?:character varying|character|text|integer|bigint|smallint|boolean|double precision"
                    + "|bytea|jsonb?|numeric|timestamp(?: without time zone)?|timestamp with time zone)"
                    + "(?:\\(\\d+\\))?(?:\\[\\])?");

    private SchemaSnapshot() {}

    static String capture(DataSource dataSource) {
        return capture(dataSource, DatabaseVendor.of(dataSource));
    }

    static String capture(DataSource dataSource, DatabaseVendor vendor) {
        Map<String, TableShape> tables = switch (vendor) {
            case SQLITE -> captureSqlite(dataSource);
            case MYSQL -> captureMySql(dataSource);
            case POSTGRESQL -> capturePostgres(dataSource);
        };
        String rendered = render(vendor.name().toLowerCase(Locale.ROOT), tables);
        guard(rendered, vendor);
        return rendered;
    }

    /**
     * Creates a disposable database, migrates it from zero with the production {@link FlywayMigrator} and
     * captures its schema. Both real-engine gates have a superuser-equivalent account, so the temporary
     * database is dropped again even when the assertion fails.
     */
    static String captureFreshMySql(String jdbcUrl, String username, String password) {
        String database =
                "lp_schema_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String adminUrl = replaceDatabase(jdbcUrl, "");
        String targetUrl = replaceDatabase(jdbcUrl, database);
        try (HikariDataSource admin = dataSource(adminUrl, username, password)) {
            try (Connection connection = admin.getConnection();
                    Statement statement = connection.createStatement()) {
                statement.execute("CREATE DATABASE `" + database + "`");
            }
            try (HikariDataSource target = dataSource(targetUrl, username, password)) {
                new FlywayMigrator(target);
                return capture(target, DatabaseVendor.MYSQL);
            } finally {
                try (Connection connection = admin.getConnection();
                        Statement statement = connection.createStatement()) {
                    statement.execute("DROP DATABASE IF EXISTS `" + database + "`");
                }
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("cannot capture a from-zero MySQL schema snapshot", failure);
        }
    }

    static String captureFreshPostgres(String jdbcUrl, String username, String password) {
        String database =
                "lp_schema_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String adminUrl = replaceDatabase(jdbcUrl, "postgres");
        String targetUrl = replaceDatabase(jdbcUrl, database);
        try (HikariDataSource admin = dataSource(adminUrl, username, password)) {
            try (Connection connection = admin.getConnection();
                    Statement statement = connection.createStatement()) {
                statement.execute("CREATE DATABASE \"" + database + "\"");
            }
            try (HikariDataSource target = dataSource(targetUrl, username, password)) {
                new FlywayMigrator(target);
                return capture(target, DatabaseVendor.POSTGRESQL);
            } finally {
                try (Connection connection = admin.getConnection();
                        Statement statement = connection.createStatement()) {
                    statement.execute("DROP DATABASE IF EXISTS \"" + database + "\" WITH (FORCE)");
                }
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("cannot capture a from-zero PostgreSQL schema snapshot", failure);
        }
    }

    static void assertMatches(String dialect, String actual) {
        Path file = Path.of("src", "test", "resources", "db", "schema", dialect + ".snapshot");
        if (Boolean.getBoolean(WRITE_PROPERTY)) {
            try {
                Files.createDirectories(file.getParent());
                Files.writeString(file, actual);
                return;
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
        String expected = resource("db/schema/" + dialect + ".snapshot");
        if (expected.equals(actual)) {
            return;
        }
        List<String> expectedLines = expected.lines().toList();
        List<String> actualLines = actual.lines().toList();
        Set<String> expectedSet = new LinkedHashSet<>(expectedLines);
        Set<String> actualSet = new LinkedHashSet<>(actualLines);
        List<String> missing = expectedSet.stream()
                .filter(line -> !actualSet.contains(line))
                .limit(25)
                .toList();
        List<String> extra = actualSet.stream()
                .filter(line -> !expectedSet.contains(line))
                .limit(25)
                .toList();
        int firstDifference = firstDifference(expectedLines, actualLines);
        fail("schema snapshot drift for " + dialect + " at line " + (firstDifference + 1)
                + " (regenerate on purpose with -Dlightningpom.schema.write=true against a live engine):"
                + "\n  missing from the migrated schema:\n    " + String.join("\n    ", missing)
                + "\n  unexpected in the migrated schema:\n    " + String.join("\n    ", extra));
    }

    private static HikariDataSource dataSource(String url, String username, String password) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(username);
        config.setPassword(password);
        // Flyway holds a migration connection and a schema-history connection at the same time on PostgreSQL.
        config.setMaximumPoolSize(4);
        config.setMinimumIdle(1);
        return new HikariDataSource(config);
    }

    /** Keeps the query string, replaces the database path segment of a JDBC URL. */
    private static String replaceDatabase(String jdbcUrl, String database) {
        int scheme = jdbcUrl.indexOf("://");
        int hostStart = scheme + 3;
        int query = jdbcUrl.indexOf('?', hostStart);
        int pathStart = jdbcUrl.indexOf('/', hostStart);
        if (pathStart < 0 || (query >= 0 && pathStart > query)) {
            pathStart = query < 0 ? jdbcUrl.length() : query;
        }
        String base = jdbcUrl.substring(0, pathStart);
        String params = query < 0 ? "" : jdbcUrl.substring(query);
        return base + "/" + database + params;
    }

    private static void guard(String rendered, DatabaseVendor vendor) {
        long tables = count(rendered, "table ");
        long columns = count(rendered, "  column ");
        long indexes = count(rendered, "  index ");
        long uniqueConstraints = count(rendered, "  unique-constraint ");
        long foreignKeys = count(rendered, "  foreign-key ");
        long checks = count(rendered, "  check ");
        if (tables < TABLES_FLOOR
                || columns < COLUMNS_FLOOR
                || indexes + uniqueConstraints < INDEXES_FLOOR
                || foreignKeys < FOREIGN_KEYS_FLOOR
                || checks < CHECKS_FLOOR) {
            throw new AssertionError("schema snapshot for " + vendor + " looks truncated: tables=" + tables
                    + " columns=" + columns + " indexes=" + (indexes + uniqueConstraints) + " foreignKeys="
                    + foreignKeys + " checks=" + checks);
        }
        Set<String> tableNames = new LinkedHashSet<>();
        rendered.lines()
                .filter(line -> line.startsWith("table "))
                .forEach(
                        line -> tableNames.add(line.substring("table ".length()).toLowerCase(Locale.ROOT)));
        if (tableNames.size() != tables) {
            throw new AssertionError("schema snapshot for " + vendor + " has duplicate table names");
        }
        String table = "";
        for (String line : rendered.lines().toList()) {
            if (line.startsWith("table ")) {
                table = line.substring("table ".length());
            } else if (line.startsWith("  foreign-key ")) {
                Matcher matcher = Pattern.compile("-> ([A-Za-z0-9_]+)\\(").matcher(line);
                if (!matcher.find()) {
                    throw new AssertionError("unparseable foreign key in " + vendor + " snapshot: " + line);
                }
                String target = matcher.group(1).toLowerCase(Locale.ROOT);
                if (!tableNames.contains(target)) {
                    throw new AssertionError("schema snapshot for " + vendor + " has a dangling foreign key: " + table
                            + " -> " + target);
                }
            }
        }
    }

    private static long count(String rendered, String prefix) {
        return rendered.lines().filter(line -> line.startsWith(prefix)).count();
    }

    private static int firstDifference(List<String> expected, List<String> actual) {
        int limit = Math.min(expected.size(), actual.size());
        for (int index = 0; index < limit; index++) {
            if (!expected.get(index).equals(actual.get(index))) {
                return index;
            }
        }
        return limit;
    }

    private static String resource(String path) {
        try (InputStream in = SchemaSnapshot.class.getClassLoader().getResourceAsStream(path)) {
            assertNotNull(in, "missing classpath resource " + path + " - regenerate the schema snapshot");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static String render(String dialect, Map<String, TableShape> tables) {
        List<String> lines = new ArrayList<>();
        lines.add("# Schema snapshot for " + dialect + " after migrating a fresh database from zero.");
        lines.add("# Generated by SchemaSnapshotTest; regenerate with -Dlightningpom.schema.write=true.");
        for (TableShape table : tables.values()) {
            lines.add("table " + table.name);
            for (ColumnShape column : table.columns) {
                lines.add("  column " + column);
            }
            if (!table.primaryKey.isEmpty()) {
                lines.add("  primary-key (" + String.join(",", table.primaryKey) + ")");
            }
            table.indexes.stream()
                    .sorted(Comparator.comparing(IndexShape::sortKey))
                    .forEach(index -> lines.add("  index " + index));
            table.uniqueConstraints.stream()
                    .sorted(Comparator.comparing(columns -> String.join(",", columns)))
                    .forEach(columns -> lines.add("  unique-constraint (" + String.join(",", columns) + ")"));
            table.foreignKeys.stream()
                    .sorted(Comparator.comparing(ForeignKeyShape::sortKey))
                    .forEach(key -> lines.add("  foreign-key " + key));
            table.checks.stream()
                    .sorted(Comparator.comparing(CheckShape::name))
                    .forEach(check -> lines.add("  check " + check));
        }
        return String.join("\n", lines) + "\n";
    }

    private static Map<String, TableShape> captureSqlite(DataSource dataSource) {
        Map<String, TableShape> tables = new TreeMap<>();
        try (Connection connection = dataSource.getConnection()) {
            Map<String, String> ddl = new TreeMap<>();
            List<String> names = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                            "SELECT name, sql FROM sqlite_master WHERE type = 'table'"
                                    + " AND name NOT LIKE 'sqlite_%' AND name <> 'flyway_schema_history' ORDER BY name");
                    ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    names.add(rows.getString(1));
                    ddl.put(rows.getString(1), rows.getString(2));
                }
            }
            for (String table : names) {
                TableShape shape = new TableShape(table);
                Map<String, String> generated = sqliteGeneratedExpressions(ddl.getOrDefault(table, ""));
                List<String> primaryKey = new ArrayList<>();
                Map<Integer, String> primaryKeyOrder = new TreeMap<>();
                try (PreparedStatement statement =
                                connection.prepareStatement("PRAGMA table_xinfo(\"" + table + "\")");
                        ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        String name = rows.getString("name").toLowerCase(Locale.ROOT);
                        String declared = rows.getString("type");
                        int notNull = rows.getInt("notnull");
                        int pk = rows.getInt("pk");
                        int hidden = rows.getInt("hidden");
                        String defaultValue = normalizeDefault(rows.getString("dflt_value"), false);
                        if (pk > 0) {
                            primaryKeyOrder.put(pk, name);
                        }
                        shape.columns.add(new ColumnShape(
                                name,
                                normalizeSqliteType(declared),
                                notNull == 0 && pk == 0,
                                defaultValue,
                                hidden >= 2 ? generated.getOrDefault(name, "generated") : "",
                                ""));
                    }
                }
                shape.columns.sort(Comparator.comparing(ColumnShape::name));
                primaryKey.addAll(primaryKeyOrder.values());
                shape.primaryKey.addAll(primaryKey);
                captureSqliteIndexes(connection, shape);
                captureSqliteForeignKeys(connection, shape);
                shape.checks.addAll(extractSqliteChecks(ddl.getOrDefault(table, "")));
                tables.put(table.toLowerCase(Locale.ROOT), shape);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("cannot capture the SQLite schema snapshot", failure);
        }
        return tables;
    }

    private static void captureSqliteIndexes(Connection connection, TableShape shape) throws SQLException {
        record RawIndex(String name, boolean unique, String origin) {}
        List<RawIndex> indexes = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("PRAGMA index_list(\"" + shape.name + "\")");
                ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                String origin = rows.getString("origin");
                if ("pk".equals(origin)) {
                    continue;
                }
                indexes.add(new RawIndex(rows.getString("name"), rows.getInt("unique") != 0, origin));
            }
        }
        for (RawIndex index : indexes) {
            String lowerName = index.name().toLowerCase(Locale.ROOT);
            String sql = null;
            try (PreparedStatement statement =
                    connection.prepareStatement("SELECT sql FROM sqlite_master WHERE type = 'index' AND name = ?")) {
                statement.setString(1, index.name());
                try (ResultSet rows = statement.executeQuery()) {
                    if (rows.next()) {
                        sql = rows.getString(1);
                    }
                }
            }
            if (sql != null) {
                shape.indexes.add(new IndexShape(lowerName, normalizeSql(sql)));
            } else if ("u".equals(index.origin())) {
                shape.uniqueConstraints.add(sqliteIndexColumns(connection, index.name()));
            }
        }
    }

    private static List<String> sqliteIndexColumns(Connection connection, String index) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("PRAGMA index_info(\"" + index + "\")");
                ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                String name = rows.getString("name");
                columns.add(name == null ? "<expression>" : name.toLowerCase(Locale.ROOT));
            }
        }
        return columns;
    }

    private static void captureSqliteForeignKeys(Connection connection, TableShape shape) throws SQLException {
        Map<Integer, List<String[]>> grouped = new LinkedHashMap<>();
        try (PreparedStatement statement =
                        connection.prepareStatement("PRAGMA foreign_key_list(\"" + shape.name + "\")");
                ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                int id = rows.getInt("id");
                grouped.computeIfAbsent(id, ignored -> new ArrayList<>()).add(new String[] {
                    rows.getString("from"),
                    rows.getString("table"),
                    rows.getString("to"),
                    rows.getString("on_delete"),
                    rows.getString("on_update"),
                    String.valueOf(rows.getInt("seq"))
                });
            }
        }
        for (List<String[]> parts : grouped.values()) {
            parts.sort(Comparator.comparingInt(part -> Integer.parseInt(part[5])));
            List<String> columns =
                    parts.stream().map(part -> part[0].toLowerCase(Locale.ROOT)).toList();
            List<String> referenced = parts.stream()
                    .map(part -> part[2] == null ? "" : part[2].toLowerCase(Locale.ROOT))
                    .toList();
            shape.foreignKeys.add(new ForeignKeyShape(
                    "",
                    columns,
                    parts.getFirst()[1].toLowerCase(Locale.ROOT),
                    referenced,
                    normalizeAction(parts.getFirst()[3]),
                    normalizeAction(parts.getFirst()[4])));
        }
    }

    private static List<CheckShape> extractSqliteChecks(String ddl) {
        List<CheckShape> checks = new ArrayList<>();
        String sql = ddl == null ? "" : ddl;
        Matcher matcher = Pattern.compile("(?i)\\bCHECK\\s*\\(").matcher(sql);
        int ordinal = 0;
        while (matcher.find()) {
            ordinal++;
            int open = matcher.end() - 1;
            int close = matchingParen(sql, open);
            if (close < 0) {
                continue;
            }
            String expression = normalizeExpression(sql.substring(open + 1, close));
            String before = sql.substring(0, matcher.start()).stripTrailing();
            Matcher name = Pattern.compile("(?is)\\bCONSTRAINT\\s+([A-Za-z_][A-Za-z0-9_]*)$")
                    .matcher(before);
            String constraintName = name.find() ? name.group(1).toLowerCase(Locale.ROOT) : "unnamed_" + ordinal;
            checks.add(new CheckShape(constraintName, expression));
        }
        return checks;
    }

    private static Map<String, String> sqliteGeneratedExpressions(String ddl) {
        Map<String, String> generated = new LinkedHashMap<>();
        String sql = ddl == null ? "" : ddl;
        Matcher matcher = Pattern.compile(
                        "(?im)^\\s*\"?([A-Za-z_][A-Za-z0-9_]*)\"?\\s+[^\\n]*?\\bGENERATED\\s+ALWAYS\\s+AS\\s*\\(")
                .matcher(sql);
        while (matcher.find()) {
            int open = matcher.end() - 1;
            int close = matchingParen(sql, open);
            if (close > open) {
                generated.put(
                        matcher.group(1).toLowerCase(Locale.ROOT), normalizeExpression(sql.substring(open + 1, close)));
            }
        }
        return generated;
    }

    private static int matchingParen(String text, int open) {
        int depth = 0;
        boolean inString = false;
        for (int index = open; index < text.length(); index++) {
            char c = text.charAt(index);
            if (c == '\'') {
                inString = !inString;
            } else if (!inString && c == '(') {
                depth++;
            } else if (!inString && c == ')') {
                depth--;
                if (depth == 0) {
                    return index;
                }
            }
        }
        return -1;
    }

    private static Map<String, TableShape> captureMySql(DataSource dataSource) {
        Map<String, TableShape> tables = new TreeMap<>();
        try (Connection connection = dataSource.getConnection()) {
            String schema = connection.getCatalog();
            List<String> names = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT table_name FROM information_schema.tables WHERE table_schema = ?"
                            + " AND table_type = 'BASE TABLE' AND table_name <> 'flyway_schema_history'"
                            + " ORDER BY table_name")) {
                statement.setString(1, schema);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        names.add(rows.getString(1));
                    }
                }
            }
            for (String name : names) {
                tables.put(name.toLowerCase(Locale.ROOT), new TableShape(name));
            }

            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT table_name, column_name, column_type, is_nullable, column_default, generation_expression,"
                            + " collation_name FROM information_schema.columns WHERE table_schema = ?"
                            + " AND table_name <> 'flyway_schema_history' ORDER BY table_name, ordinal_position")) {
                statement.setString(1, schema);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        TableShape shape = tables.get(rows.getString(1).toLowerCase(Locale.ROOT));
                        String collation = rows.getString(7);
                        shape.columns.add(new ColumnShape(
                                rows.getString(2).toLowerCase(Locale.ROOT),
                                normalizeMySqlType(rows.getString(3)),
                                "YES".equalsIgnoreCase(rows.getString(4)),
                                normalizeDefault(rows.getString(5), true),
                                normalizeExpression(rows.getString(6)),
                                collation != null
                                                && collation
                                                        .toLowerCase(Locale.ROOT)
                                                        .endsWith("_bin")
                                        ? "binary"
                                        : ""));
                    }
                }
            }
            tables.values().forEach(shape -> shape.columns.sort(Comparator.comparing(ColumnShape::name)));

            Map<String, Map<String, List<String>>> indexes = new TreeMap<>();
            Map<String, List<String[]>> indexRows = new TreeMap<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT table_name, index_name, non_unique, seq_in_index, column_name, expression, index_type,"
                            + " collation, sub_part"
                            + " FROM information_schema.statistics WHERE table_schema = ?"
                            + " AND table_name <> 'flyway_schema_history'"
                            + " ORDER BY table_name, index_name, seq_in_index")) {
                statement.setString(1, schema);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        String table = rows.getString(1).toLowerCase(Locale.ROOT);
                        String index = rows.getString(2).toLowerCase(Locale.ROOT);
                        if ("primary".equals(index)) {
                            tables.get(table).primaryKey.add(rows.getString(5).toLowerCase(Locale.ROOT));
                            continue;
                        }
                        String key = table + "|" + index;
                        String column = rows.getString(6) != null
                                ? normalizeExpression(rows.getString(6))
                                : rows.getString(5).toLowerCase(Locale.ROOT);
                        if (rows.getObject(9) != null) {
                            column += "(" + rows.getObject(9) + ")";
                        }
                        if ("D".equalsIgnoreCase(rows.getString(8))) {
                            column += " desc";
                        }
                        indexRows
                                .computeIfAbsent(key, ignored -> new ArrayList<>())
                                .add(new String[] {
                                    table,
                                    index,
                                    String.valueOf(rows.getInt(3) == 0),
                                    column,
                                    rows.getString(7).toLowerCase(Locale.ROOT)
                                });
                    }
                }
            }
            for (List<String[]> parts : indexRows.values()) {
                String[] first = parts.getFirst();
                List<String> columns = parts.stream().map(part -> part[3]).toList();
                tables.get(first[0])
                        .indexes
                        .add(new IndexShape(
                                first[1],
                                "unique=" + first[2] + " " + first[4] + " (" + String.join(",", columns) + ")"));
            }

            Map<String, List<String[]>> foreignKeys = new TreeMap<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT k.table_name, k.constraint_name, k.column_name, k.referenced_table_name,"
                            + " k.referenced_column_name, r.delete_rule, r.update_rule"
                            + " FROM information_schema.key_column_usage k"
                            + " JOIN information_schema.referential_constraints r"
                            + " ON r.constraint_schema = k.constraint_schema AND r.constraint_name = k.constraint_name"
                            + " AND r.table_name = k.table_name"
                            + " WHERE k.table_schema = ? AND k.referenced_table_name IS NOT NULL"
                            + " AND k.table_name <> 'flyway_schema_history'"
                            + " ORDER BY k.table_name, k.constraint_name, k.ordinal_position")) {
                statement.setString(1, schema);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        String key = rows.getString(1).toLowerCase(Locale.ROOT) + "|"
                                + rows.getString(2).toLowerCase(Locale.ROOT);
                        foreignKeys
                                .computeIfAbsent(key, ignored -> new ArrayList<>())
                                .add(new String[] {
                                    rows.getString(1).toLowerCase(Locale.ROOT),
                                    rows.getString(2).toLowerCase(Locale.ROOT),
                                    rows.getString(3).toLowerCase(Locale.ROOT),
                                    rows.getString(4).toLowerCase(Locale.ROOT),
                                    rows.getString(5).toLowerCase(Locale.ROOT),
                                    rows.getString(6),
                                    rows.getString(7)
                                });
                    }
                }
            }
            for (List<String[]> parts : foreignKeys.values()) {
                String[] first = parts.getFirst();
                tables.get(first[0])
                        .foreignKeys
                        .add(new ForeignKeyShape(
                                first[1],
                                parts.stream().map(part -> part[2]).toList(),
                                first[3],
                                parts.stream().map(part -> part[4]).toList(),
                                normalizeAction(first[5]),
                                normalizeAction(first[6])));
            }

            try (PreparedStatement statement =
                    connection.prepareStatement("SELECT t.table_name, c.constraint_name, c.check_clause"
                            + " FROM information_schema.check_constraints c"
                            + " JOIN information_schema.table_constraints t"
                            + " ON t.constraint_schema = c.constraint_schema AND t.constraint_name = c.constraint_name"
                            + " WHERE c.constraint_schema = ? AND t.table_name <> 'flyway_schema_history'"
                            + " ORDER BY t.table_name, c.constraint_name")) {
                statement.setString(1, schema);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        TableShape shape = tables.get(rows.getString(1).toLowerCase(Locale.ROOT));
                        shape.checks.add(new CheckShape(
                                rows.getString(2).toLowerCase(Locale.ROOT), normalizeExpression(rows.getString(3))));
                    }
                }
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("cannot capture the MySQL schema snapshot", failure);
        }
        return tables;
    }

    private static Map<String, TableShape> capturePostgres(DataSource dataSource) {
        Map<String, TableShape> tables = new TreeMap<>();
        try (Connection connection = dataSource.getConnection()) {
            try (PreparedStatement statement = connection.prepareStatement(
                            "SELECT table_name FROM information_schema.tables WHERE table_schema = current_schema()"
                                    + " AND table_type = 'BASE TABLE' AND table_name <> 'flyway_schema_history'"
                                    + " ORDER BY table_name");
                    ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String name = rows.getString(1);
                    tables.put(name.toLowerCase(Locale.ROOT), new TableShape(name));
                }
            }

            try (PreparedStatement statement = connection.prepareStatement(
                            "SELECT c.relname, a.attname, format_type(a.atttypid, a.atttypmod), a.attnotnull,"
                                    + " pg_get_expr(d.adbin, d.adrelid), a.attgenerated"
                                    + " FROM pg_attribute a"
                                    + " JOIN pg_class c ON c.oid = a.attrelid"
                                    + " JOIN pg_namespace n ON n.oid = c.relnamespace"
                                    + " LEFT JOIN pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum"
                                    + " WHERE n.nspname = current_schema() AND c.relkind = 'r' AND a.attnum > 0"
                                    + " AND NOT a.attisdropped AND c.relname <> 'flyway_schema_history'"
                                    + " ORDER BY c.relname, a.attnum");
                    ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    TableShape shape = tables.get(rows.getString(1).toLowerCase(Locale.ROOT));
                    boolean generated = !rows.getString(6).isEmpty();
                    shape.columns.add(new ColumnShape(
                            rows.getString(2).toLowerCase(Locale.ROOT),
                            normalizePostgresType(rows.getString(3)),
                            !rows.getBoolean(4),
                            generated ? "" : normalizeDefault(rows.getString(5), false),
                            generated ? normalizeExpression(rows.getString(5)) : "",
                            ""));
                }
            }
            tables.values().forEach(shape -> shape.columns.sort(Comparator.comparing(ColumnShape::name)));

            try (PreparedStatement statement =
                            connection.prepareStatement("SELECT t.relname, a.attname, u.ord FROM pg_constraint con"
                                    + " JOIN pg_class t ON t.oid = con.conrelid"
                                    + " JOIN pg_namespace n ON n.oid = t.relnamespace"
                                    + " CROSS JOIN LATERAL unnest(con.conkey) WITH ORDINALITY AS u(attnum, ord)"
                                    + " JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = u.attnum"
                                    + " WHERE n.nspname = current_schema() AND con.contype = 'p'"
                                    + " AND t.relname <> 'flyway_schema_history'"
                                    + " ORDER BY t.relname, u.ord");
                    ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    tables.get(rows.getString(1).toLowerCase(Locale.ROOT))
                            .primaryKey
                            .add(rows.getString(2).toLowerCase(Locale.ROOT));
                }
            }

            try (PreparedStatement statement = connection.prepareStatement(
                            "SELECT t.relname, i.relname, x.indisunique, pg_get_indexdef(x.indexrelid)"
                                    + " FROM pg_index x"
                                    + " JOIN pg_class i ON i.oid = x.indexrelid"
                                    + " JOIN pg_class t ON t.oid = x.indrelid"
                                    + " JOIN pg_namespace n ON n.oid = t.relnamespace"
                                    + " WHERE n.nspname = current_schema() AND NOT x.indisprimary"
                                    + " AND t.relname <> 'flyway_schema_history'"
                                    + " ORDER BY t.relname, i.relname");
                    ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    TableShape shape = tables.get(rows.getString(1).toLowerCase(Locale.ROOT));
                    String name = rows.getString(2).toLowerCase(Locale.ROOT);
                    shape.indexes.add(new IndexShape(
                            name, "unique=" + rows.getBoolean(3) + " " + normalizePostgresIndexDef(rows.getString(4))));
                }
            }

            try (PreparedStatement statement = connection.prepareStatement("SELECT t.relname, con.conname,"
                            + " (SELECT string_agg(a.attname, ',' ORDER BY u.ord)"
                            + "  FROM unnest(con.conkey) WITH ORDINALITY AS u(attnum, ord)"
                            + "  JOIN pg_attribute a ON a.attrelid = con.conrelid AND a.attnum = u.attnum),"
                            + " rt.relname,"
                            + " (SELECT string_agg(a.attname, ',' ORDER BY u.ord)"
                            + "  FROM unnest(con.confkey) WITH ORDINALITY AS u(attnum, ord)"
                            + "  JOIN pg_attribute a ON a.attrelid = con.confrelid AND a.attnum = u.attnum),"
                            + " con.confdeltype, con.confupdtype"
                            + " FROM pg_constraint con"
                            + " JOIN pg_class t ON t.oid = con.conrelid"
                            + " JOIN pg_namespace n ON n.oid = t.relnamespace"
                            + " JOIN pg_class rt ON rt.oid = con.confrelid"
                            + " WHERE n.nspname = current_schema() AND con.contype = 'f'"
                            + " AND t.relname <> 'flyway_schema_history'"
                            + " ORDER BY t.relname, con.conname");
                    ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    TableShape shape = tables.get(rows.getString(1).toLowerCase(Locale.ROOT));
                    shape.foreignKeys.add(new ForeignKeyShape(
                            rows.getString(2).toLowerCase(Locale.ROOT),
                            List.of(rows.getString(3).toLowerCase(Locale.ROOT).split(",")),
                            rows.getString(4).toLowerCase(Locale.ROOT),
                            List.of(rows.getString(5).toLowerCase(Locale.ROOT).split(",")),
                            postgresAction(rows.getString(6)),
                            postgresAction(rows.getString(7))));
                }
            }

            try (PreparedStatement statement =
                            connection.prepareStatement("SELECT t.relname, con.conname, pg_get_constraintdef(con.oid)"
                                    + " FROM pg_constraint con"
                                    + " JOIN pg_class t ON t.oid = con.conrelid"
                                    + " JOIN pg_namespace n ON n.oid = t.relnamespace"
                                    + " WHERE n.nspname = current_schema() AND con.contype = 'c'"
                                    + " AND t.relname <> 'flyway_schema_history'"
                                    + " ORDER BY t.relname, con.conname");
                    ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    TableShape shape = tables.get(rows.getString(1).toLowerCase(Locale.ROOT));
                    shape.checks.add(new CheckShape(
                            rows.getString(2).toLowerCase(Locale.ROOT), normalizeExpression(rows.getString(3))));
                }
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("cannot capture the PostgreSQL schema snapshot", failure);
        }
        return tables;
    }

    private static String normalizeSqliteType(String declared) {
        String type = declared == null ? "" : declared.trim().toLowerCase(Locale.ROOT);
        return switch (type) {
            case "int", "integer" -> "integer";
            case "double", "real" -> "double";
            case "text", "longtext", "mediumtext" -> "text";
            default -> type;
        };
    }

    private static String normalizeMySqlType(String declared) {
        String type = declared.trim().toLowerCase(Locale.ROOT);
        if (type.equals("tinyint(1)")) {
            return "boolean";
        }
        return type.replaceAll("^(tinyint|smallint|mediumint|int|integer|bigint)\\(\\d+\\)", "$1");
    }

    private static String normalizePostgresType(String declared) {
        String type = declared.trim().toLowerCase(Locale.ROOT);
        if (type.startsWith("character varying")) {
            return "varchar" + type.substring("character varying".length());
        }
        if (type.startsWith("character(")) {
            return "char" + type.substring("character".length());
        }
        if (type.equals("integer")) {
            return "int";
        }
        if (type.equals("double precision")) {
            return "double";
        }
        if (type.equals("timestamp without time zone")) {
            return "timestamp";
        }
        if (type.equals("timestamp with time zone")) {
            return "timestamptz";
        }
        return type;
    }

    private static String normalizeDefault(String raw, boolean mysql) {
        if (raw == null) {
            return "";
        }
        String value = normalizeExpression(raw);
        if (value.isEmpty() || value.equals("null") || value.startsWith("null::")) {
            return "";
        }
        if (mysql) {
            value = cleanMySqlLiterals(value);
        }
        value = PG_CAST.matcher(value).replaceAll("");
        value = value.replaceAll("\\s+", " ").trim();
        if (value.equals("null") || value.startsWith("null::")) {
            return "";
        }
        return value;
    }

    private static String normalizeExpression(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.toLowerCase(Locale.ROOT).replace("`", "");
        value = cleanMySqlLiterals(value);
        return value.replaceAll("\\s+", " ").trim();
    }

    private static String cleanMySqlLiterals(String value) {
        String cleaned = MYSQL_ESCAPED_LITERAL.matcher(value).replaceAll("'");
        return cleaned.replace("\\'", "'");
    }

    private static String normalizeSql(String sql) {
        String value = normalizeExpression(sql);
        return value.endsWith(";") ? value.substring(0, value.length() - 1).trim() : value;
    }

    private static String normalizePostgresIndexDef(String definition) {
        String value = normalizeExpression(definition);
        return value.replace(" on public.", " on ");
    }

    private static String normalizeAction(String action) {
        if (action == null) {
            return "";
        }
        return action.trim().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private static String postgresAction(String code) {
        if (code == null || code.isEmpty()) {
            return "";
        }
        return switch (code.charAt(0)) {
            case 'a' -> "no action";
            case 'r' -> "restrict";
            case 'c' -> "cascade";
            case 'n' -> "set null";
            case 'd' -> "set default";
            default -> code.toLowerCase(Locale.ROOT);
        };
    }

    private static final class TableShape {
        private final String name;
        private final List<ColumnShape> columns = new ArrayList<>();
        private final List<String> primaryKey = new ArrayList<>();
        private final List<IndexShape> indexes = new ArrayList<>();
        private final List<List<String>> uniqueConstraints = new ArrayList<>();
        private final List<ForeignKeyShape> foreignKeys = new ArrayList<>();
        private final List<CheckShape> checks = new ArrayList<>();

        private TableShape(String name) {
            this.name = name;
        }
    }

    private record ColumnShape(
            String name, String type, boolean nullable, String defaultValue, String generated, String collation) {
        @Override
        public String toString() {
            StringBuilder out =
                    new StringBuilder(name).append(' ').append(type).append(nullable ? " null" : " not-null");
            if (!defaultValue.isEmpty()) {
                out.append(" default=").append(defaultValue);
            }
            if (!collation.isEmpty()) {
                out.append(" collation=").append(collation);
            }
            if (!generated.isEmpty()) {
                out.append(" generated=").append(generated);
            }
            return out.toString();
        }
    }

    private record IndexShape(String name, String definition) {
        private String sortKey() {
            return name;
        }

        @Override
        public String toString() {
            return name + " " + definition;
        }
    }

    private record ForeignKeyShape(
            String name,
            List<String> columns,
            String referencedTable,
            List<String> referencedColumns,
            String onDelete,
            String onUpdate) {
        private String sortKey() {
            return String.join(",", columns) + "|" + referencedTable + "|" + String.join(",", referencedColumns);
        }

        @Override
        public String toString() {
            return (name.isEmpty() ? "" : name + " ") + "(" + String.join(",", columns) + ") -> " + referencedTable
                    + "(" + String.join(",", referencedColumns) + ") on-delete=" + onDelete + " on-update=" + onUpdate;
        }
    }

    private record CheckShape(String name, String expression) {
        @Override
        public String toString() {
            return name + " " + expression;
        }
    }
}
