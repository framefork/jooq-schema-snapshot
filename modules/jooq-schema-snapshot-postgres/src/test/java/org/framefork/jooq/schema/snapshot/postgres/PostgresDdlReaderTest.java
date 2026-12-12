package org.framefork.jooq.schema.snapshot.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.framefork.jooq.schema.snapshot.SnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.jooq.meta.InOutDefinition;
import org.jooq.util.xml.jaxb.CheckConstraint;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.ForeignKeyRule;
import org.jooq.util.xml.jaxb.IdentityGeneration;
import org.jooq.util.xml.jaxb.Index;
import org.jooq.util.xml.jaxb.IndexColumnUsage;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.KeyColumnUsage;
import org.jooq.util.xml.jaxb.ReferentialConstraint;
import org.jooq.util.xml.jaxb.Schema;
import org.jooq.util.xml.jaxb.Sequence;
import org.jooq.util.xml.jaxb.Table;
import org.jooq.util.xml.jaxb.TableType;
import org.jooq.util.xml.jaxb.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PostgresDdlReaderTest
{

    @TempDir
    Path dir;

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        // type | data type | length | precision | scale | type's name
        "integer | integer | 0 | 32 | 0 | int4",
        "double precision | double precision | 0 | 53 | 0 | float8",
        "numeric | numeric | 0 | 0 | 0 | numeric",
        "numeric(12,4) | numeric | 0 | 12 | 4 | numeric",
        "numeric(5,-2) | numeric | 0 | 5 | 2046 | numeric",
        "character varying(7) | character varying | 7 | 0 | 0 | varchar",
        "bpchar | character | 0 | 0 | 0 | bpchar",
        "bit varying(8) | bit varying | 8 | 0 | 0 | varbit",
        "\"char\" | \"char\" | 0 | 0 | 0 | char",
        "timestamp without time zone | timestamp without time zone | 0 | 6 | 0 | timestamp",
        "timestamp(3) with time zone | timestamp with time zone | 0 | 3 | 0 | timestamptz",
        "interval | interval | 0 | 6 | 0 | interval",
        "interval year to month | INTERVAL YEAR TO MONTH | 0 | 6 | 0 | interval",
        "interval day to second(3) | INTERVAL DAY TO SECOND | 0 | 3 | 0 | interval",
        "integer[] | int4 ARRAY | 0 | 0 | 0 | int4",
        "character varying(5)[][] | varchar ARRAY ARRAY | 5 | 0 | 0 | varchar",
        "bit(4)[] | bit ARRAY | 0 | 0 | 0 | bit",
        "timestamp(2) without time zone[] | timestamp ARRAY | 0 | 2 | 0 | timestamp",
        "interval year[] | interval ARRAY | 0 | 0 | 0 | interval",
        "oidvector | idvector ARRAY | 0 | 0 | 0 | idvector",
    })
    void typesAreWhatJooqReadsOfThem(String type, String dataType, int length, int precision, int scale, String name) throws IOException
    {
        Column column = read("CREATE TABLE app.t (\n  c " + type + "\n);\n").getColumns().getFirst();

        assertThat(column).extracting(Column::getDataType, Column::getCharacterMaximumLength, Column::getNumericPrecision, Column::getNumericScale, Column::getUdtSchema, Column::getUdtName)
            .containsExactly(dataType, length, precision, scale, "pg_catalog", name);
    }

    @Test
    void aTypeOfAnotherSchemaHasItsOwnNameAndNoPrecision() throws IOException
    {
        InformationSchema model = read("""
            CREATE TABLE app.t (
              plain other."My Type",
              several other.state[],
              place extensions.geometry(Point,4326)
            );
            """);

        assertThat(model.getColumns()).extracting(Column::getDataType, Column::getUdtSchema, Column::getUdtName, Column::getCharacterMaximumLength)
            .containsExactly(tuple("USER-DEFINED", "other", "My Type", 0), tuple("state ARRAY", "other", "state", 0), tuple("geometry", "extensions", "geometry", 0));
    }

    @Test
    void columnAttributesAreRead() throws IOException
    {
        InformationSchema model = read("""
            CREATE TABLE app.t (
              a integer NOT NULL,
              "b,(" text COLLATE pg_catalog."C" NOT NULL DEFAULT 'x, y) DEFAULT '::text,
              c integer GENERATED ALWAYS AS ((a * 2)) STORED,
              d integer DEFAULT\s
            CASE
                WHEN true THEN 1
                ELSE 2
            END,
              e integer
            );
            """);

        assertThat(model.getColumns()).extracting(Column::getColumnName, Column::isIsNullable, Column::getColumnDefault, Column::getOrdinalPosition).containsExactly(
            tuple("a", false, null, 1),
            tuple("b,(", false, "'x, y) DEFAULT '::text", 2),
            tuple("c", true, null, 3),
            tuple("d", true, "\nCASE\n    WHEN true THEN 1\n    ELSE 2\nEND", 4),
            tuple("e", true, null, 5));
        assertThat(model.getColumns().get(2)).extracting(Column::isIsGenerated, Column::getGenerationExpression, Column::getGenerationOption).containsExactly(true, "(a * 2)", "STORED");
    }

    @Test
    void aSerialColumnIsAnIdentityUnlessTheTableHasARealOne() throws IOException
    {
        InformationSchema model = read("""
            CREATE TABLE app.serials (
              id integer NOT NULL DEFAULT nextval('app.any_seq'::regclass),
              other integer DEFAULT (nextval('app.any_seq'::regclass) + 1)
            );

            CREATE TABLE app.with_identity (
              id integer GENERATED ALWAYS AS IDENTITY NOT NULL,
              number integer NOT NULL DEFAULT nextval('app.any_seq'::regclass)
            );
            """);

        assertThat(model.getColumns()).extracting(Column::getColumnName, Column::getIdentityGeneration, Column::getColumnDefault).containsExactly(
            tuple("id", IdentityGeneration.BY_DEFAULT, null),
            tuple("other", null, "(nextval('app.any_seq'::regclass) + 1)"),
            tuple("id", IdentityGeneration.ALWAYS, null),
            tuple("number", null, "nextval('app.any_seq'::regclass)"));
    }

    @Test
    void aSequenceIsHiddenByTheColumnThatHasItsName() throws IOException
    {
        InformationSchema model = read("""
            CREATE SEQUENCE app.t_hidden_seq AS integer START 1 INCREMENT 1 MINVALUE 1 MAXVALUE 2147483647;

            CREATE SEQUENCE app.t_id_seq AS bigint START 5 INCREMENT -2 MINVALUE -9 MAXVALUE 9 CYCLE;
            COMMENT ON SEQUENCE app.t_id_seq IS 'seq';

            CREATE SEQUENCE app.t_other_seq AS smallint START 1 INCREMENT 1 MINVALUE 1 MAXVALUE 32767;

            CREATE TABLE app.t (
              id bigint DEFAULT nextval('app.other_seq'::regclass),
              hidden integer DEFAULT nextval('t_hidden_seq'::regclass)
            );
            """);

        assertThat(model.getSequences()).extracting(Sequence::getSequenceName, Sequence::getDataType, Sequence::getNumericPrecision, Sequence::getComment).containsExactly(
            tuple("t_id_seq", "bigint", 64, "seq"), tuple("t_other_seq", "smallint", 16, null));
        assertThat(model.getSequences().getFirst().getIncrement()).isEqualTo(-2);
        assertThat(model.getSequences().getFirst().getMinimumValue()).isEqualTo(-9);
        assertThat(model.getSequences().getFirst().isCycleOption()).isTrue();
        assertThat(model.getSequences().getLast()).extracting(Sequence::getStartValue, Sequence::getIncrement, Sequence::getMinimumValue, Sequence::getMaximumValue).containsOnlyNulls();
    }

    @Test
    void constraintsOfOneNameBelongToTheirTables() throws IOException
    {
        InformationSchema model = read("""
            CREATE TABLE app.a (
              id integer NOT NULL,
              CONSTRAINT a_pkey PRIMARY KEY (id),
              CONSTRAINT positive CHECK ((id > 0))
            );

            CREATE TABLE app.b (
              a_id integer,
              CONSTRAINT fk FOREIGN KEY (a_id) REFERENCES app.a(id) ON UPDATE SET NULL ON DELETE CASCADE,
              CONSTRAINT positive CHECK ((a_id > 'CHECK '::text)) NOT VALID
            );

            CREATE TABLE app.c (
              a_id integer,
              CONSTRAINT fk FOREIGN KEY (a_id) REFERENCES app.a(id) ON DELETE SET NULL (a_id) DEFERRABLE
            );
            """);

        assertThat(model.getReferentialConstraints()).extracting(ReferentialConstraint::getConstraintCatalog, ReferentialConstraint::getConstraintName,
            ReferentialConstraint::getUniqueConstraintCatalog, ReferentialConstraint::getDeleteRule, ReferentialConstraint::getUpdateRule).containsExactly(
                tuple("b", "fk", "a", ForeignKeyRule.CASCADE, ForeignKeyRule.SET_NULL), tuple("c", "fk", "a", ForeignKeyRule.SET_NULL, ForeignKeyRule.NO_ACTION));
        assertThat(model.getCheckConstraints()).extracting(CheckConstraint::getConstraintCatalog, CheckConstraint::getCheckClause)
            .containsExactly(tuple("a", "((id > 0))"), tuple("b", "((a_id > ''::text)) NOT VALID"));
    }

    @Test
    void aForeignKeyPairsItsColumnsWithTheKeysColumnsByTheirNames() throws IOException
    {
        InformationSchema model = read("""
            CREATE TABLE app.a (
              x integer,
              period integer,
              CONSTRAINT a_key UNIQUE (x, period)
            );

            CREATE TABLE app.b (
              p integer,
              y integer,
              CONSTRAINT fk FOREIGN KEY (p, y) REFERENCES app.a(period, x)
            );
            """);

        assertThat(model.getKeyColumnUsages()).filteredOn(usage -> usage.getConstraintName().equals("fk"))
            .extracting(KeyColumnUsage::getColumnName, KeyColumnUsage::getOrdinalPosition, KeyColumnUsage::getPositionInUniqueConstraint)
            .containsExactly(tuple("p", 1, 2), tuple("y", 2, 1));
    }

    @Test
    void theHeadersSayWhatTheDdlOfAForeignKeyDoesNot() throws IOException
    {
        InformationSchema model = read("""
            CREATE TABLE app.a (
              x integer NOT NULL,
              y integer NOT NULL,
              CONSTRAINT a_first UNIQUE (x, y),
              CONSTRAINT a_second UNIQUE (y, x)
            );
            CREATE UNIQUE INDEX a_index ON app.a USING btree (y, x);

            -- @references by_key a_second
            -- @references "By Index" a_index
            -- @constraint made_by_postgres FOREIGN KEY (b) REFERENCES app.part(id)
            CREATE TABLE app.b (
              a integer,
              b integer,
              CONSTRAINT "By Index" FOREIGN KEY (a, b) REFERENCES app.a(x, y) ON DELETE CASCADE,
              CONSTRAINT by_key FOREIGN KEY (a, b) REFERENCES app.a(x, y) ON DELETE CASCADE
            );

            CREATE TABLE app.part (
              id integer NOT NULL,
              CONSTRAINT part_pkey PRIMARY KEY (id)
            );
            """);

        assertThat(model.getReferentialConstraints()).extracting(ReferentialConstraint::getConstraintName, ReferentialConstraint::getUniqueConstraintName, ReferentialConstraint::getDeleteRule)
            .containsExactly(tuple("By Index", "a_second", null), tuple("by_key", "a_second", ForeignKeyRule.CASCADE), tuple("made_by_postgres", "part_pkey", ForeignKeyRule.NO_ACTION));
    }

    @Test
    void aForeignKeyWithoutAKeyIsLeftOutWithAWarning() throws IOException
    {
        write("schema.sql", """
            CREATE TABLE app.a (
              id integer
            );
            CREATE UNIQUE INDEX a_id ON app.a USING btree (id);

            CREATE TABLE app.b (
              a integer,
              CONSTRAINT to_index FOREIGN KEY (a) REFERENCES app.a(id),
              CONSTRAINT to_nothing FOREIGN KEY (a) REFERENCES other.a(id)
            );
            """);

        SnapshotReadResult result = PostgresDdlReader.read(dir);

        assertThat(result.informationSchema().getReferentialConstraints()).isEmpty();
        assertThat(result.warnings()).containsExactly(
            "app.b: foreign key to_index references app.a[id], which is no primary key or unique constraint in the files; left out",
            "app.b: foreign key to_nothing references other.a[id], which is no primary key or unique constraint in the files; left out");
    }

    @Test
    void indexesJooqDoesNotReadAreLeftOut() throws IOException
    {
        InformationSchema model = read("""
            CREATE TABLE app.t (
              a integer,
              "B c" text,
              lower text,
              CONSTRAINT taken CHECK ((a > 0))
            );
            CREATE INDEX expression ON app.t USING btree (((a + 1)), a);
            CREATE INDEX included ON app.t USING btree (a) INCLUDE (lower);
            CREATE INDEX "like a column" ON app.t USING btree (lower("B c") text_pattern_ops DESC, a);
            CREATE UNIQUE INDEX plain ON ONLY app.t USING btree ("B c" COLLATE pg_catalog."C" text_pattern_ops DESC NULLS LAST, a) WHERE (a > 0);

            CREATE TABLE app.u (
              a integer
            );
            CREATE INDEX taken ON app.u USING btree (a);
            """);

        assertThat(model.getIndexes()).extracting(Index::getIndexName, Index::isIsUnique).containsExactly(tuple("like a column", false), tuple("plain", true));
        assertThat(model.getIndexColumnUsages()).extracting(IndexColumnUsage::getIndexName, IndexColumnUsage::getColumnName, IndexColumnUsage::isIsDescending).containsExactly(
            tuple("like a column", "lower", true), tuple("like a column", "a", false), tuple("plain", "B c", true), tuple("plain", "a", false));
    }

    @Test
    void commentsAreRead() throws IOException
    {
        InformationSchema model = read("""
            CREATE SCHEMA IF NOT EXISTS app;
            COMMENT ON SCHEMA app IS 'it''s; a schema';

            -- only a comment
            CREATE FOREIGN TABLE app.t (
              "a.b" integer
            ) SERVER s;
            COMMENT ON FOREIGN TABLE app.t IS E'C:\\\\x\\r
            -- @constraint';
            COMMENT ON COLUMN app.t."a.b" IS 'a \\ column';
            """);

        assertThat(model.getSchemata()).extracting(Schema::getSchemaName, Schema::getComment).containsExactly(tuple("app", "it's; a schema"));
        assertThat(model.getTables()).extracting(Table::getComment).containsExactly("C:\\x\r\n-- @constraint");
        assertThat(model.getColumns()).extracting(Column::getComment).containsExactly("a \\ column");
    }

    @Test
    void aFileWithWindowsLineEndsReadsLikeOneWithout() throws IOException
    {
        InformationSchema model = read("-- @constraint fk FOREIGN KEY (a) REFERENCES app.t(a)\r\nCREATE TABLE app.t (\r\n  a integer,\r\n  CONSTRAINT k UNIQUE (a)\r\n);\r\nCOMMENT ON TABLE app.t IS 'a\r\nb';\r\n");

        assertThat(model.getTables().getFirst().getComment()).isEqualTo("a\nb");
        assertThat(model.getReferentialConstraints()).hasSize(1);
    }

    @Test
    void severalFilesAreOneSchema() throws IOException
    {
        write("a.sql", "CREATE TABLE app.a (\n  x integer,\n  CONSTRAINT fk FOREIGN KEY (x) REFERENCES other.b(x)\n);\n");
        write("b.sql", "CREATE TABLE other.b (\n  x integer,\n  CONSTRAINT k PRIMARY KEY (x)\n);\n");

        InformationSchema model = PostgresDdlReader.read(dir).informationSchema();

        assertThat(model.getSchemata()).extracting(Schema::getSchemaName).containsExactly("app", "other");
        assertThat(model.getReferentialConstraints()).hasSize(1);
    }

    @Test
    void statementsAreNamedByTheirObjects()
    {
        List<SnapshotStatement> statements = PostgresDdlReader.statements("schema.sql", """
            CREATE SCHEMA IF NOT EXISTS app;
            COMMENT ON SCHEMA app IS 'x';

            CREATE SEQUENCE app.s AS integer START 1 INCREMENT 1 MINVALUE 1 MAXVALUE 2;

            -- @references fk k
            CREATE UNLOGGED TABLE app."T 1" (
              a integer
            );
            CREATE UNIQUE INDEX i ON ONLY app."T 1" USING btree (a);
            ALTER TABLE ONLY other.p ATTACH PARTITION app."T 1" DEFAULT;
            COMMENT ON COLUMN app."T 1".a IS 'a; b';
            """);

        assertThat(statements).extracting(SnapshotStatement::schema, SnapshotStatement::name, SnapshotStatement::line).containsExactly(
            tuple(null, "app", 1), tuple(null, "app", 2), tuple("app", "s", 4), tuple("app", "T 1", 6), tuple("app", "T 1", 10), tuple("app", "T 1", 11), tuple("app", "T 1", 12));
        assertThat(statements.get(3).text()).isEqualTo("-- @references fk k\nCREATE UNLOGGED TABLE app.\"T 1\" (\n  a integer\n);");
    }

    @Test
    void errorsNameTheFileAndTheLine()
    {
        assertError("CREATE TABLE app.t (\n  a integer,\n  b integer AUTO_INCREMENT\n);\n", "schema.sql:3: the reader does not know the type integer auto_increment");
        assertError("CREATE TABLE app.t (\n  a integer,\n  b integer NOT NULL PRIMARY KEY\n);\n", "schema.sql:3: expected DEFAULT, got PRIMARY");
        assertError("CREATE SCHEMA app;\n\nDROP TABLE app.t;\n", "schema.sql:3: expected a statement of a snapshot, which starts with CREATE, ALTER TABLE ONLY, ALTER VIEW or COMMENT ON, got DROP");
        assertError("\nCREATE TRIGGER t BEFORE INSERT ON app.t EXECUTE FUNCTION app.f();\n", "schema.sql:2: expected what a snapshot creates, such as a TABLE, got TRIGGER");
        assertError("CREATE TABLE t (\n  a integer\n);\n", "schema.sql:1: expected the name with its schema, t and a dot, got (");
        assertError("CREATE TABLE app.t (\n  a integer\n)", "schema.sql:1: the statement that starts here has no ; at its end");
        assertError("CREATE TABLE app.t (\n  a integer,\n  \"b integer\n);\n", "schema.sql:3: the \" here is not closed");
        assertError("CREATE TABLE app.t (\n  a integer,\n);\n", "schema.sql:2: expected an element of the list");
        assertError("CREATE TABLE app.t (\n  a integer,\n\n  CONSTRAINT c NOT NULL a\n);\n", "schema.sql:4: expected PRIMARY KEY, UNIQUE, FOREIGN KEY, CHECK or EXCLUDE, got NOT");
        assertError("CREATE TABLE app.t (\n  a integer\n) WITH (fillfactor=50);\n", "schema.sql:3: expected the end of the table, PARTITION BY, INHERITS or SERVER, got WITH");
        assertError("-- a comment\n-- @references\nCREATE TABLE app.t ();\n", "schema.sql:2: expected a name, got the end");
        assertError("\n-- @nonsense x\nCREATE TABLE app.t ();\n", "schema.sql:2: the reader does not know the header @nonsense");
        assertError("-- @constraint x\nCREATE SCHEMA app;\n", "schema.sql:1: the header @constraint does not belong above this statement");
        assertError("CREATE SCHEMA app;\n-- @constraint x\n", "schema.sql:2: the header @constraint has no statement below it");
        assertError("CREATE SCHEMA app;\nCOMMENT ON TABLE app.t IS 'x';\n", "schema.sql:2: no statement above this one creates the table app.t");
        assertError("CREATE TABLE app.t ();\nCOMMENT ON COLUMN app.t.a IS 'x';\n", "schema.sql:2: no statement above this one creates the column a of app.t");
        assertError("CREATE TABLE app.t ();\n\nCREATE TABLE app.t ();\n", "app.t is defined twice: schema.sql:1 and schema.sql:3");
        assertError("CREATE SEQUENCE app.s AS integer START 1\n  INCREMENT x;\n", "schema.sql:2: expected a whole number, got x");
    }

    @Test
    void aDomainGivesAColumnItsBaseType() throws IOException
    {
        InformationSchema model = read("""
            CREATE DOMAIN app.amount AS numeric(5,1) NOT NULL
              CONSTRAINT positive CHECK ((VALUE > (0)::numeric))
              CONSTRAINT small CHECK ((VALUE < (9)::numeric)) NOT VALID
              DEFAULT 1;
            COMMENT ON DOMAIN app.amount IS 'x';

            CREATE DOMAIN app.over_amount AS app.amount;

            CREATE DOMAIN app.short_texts AS character varying(4)[];

            CREATE DOMAIN app.duration AS interval hour to minute;

            CREATE TABLE app.t (
              a app.amount,
              b app.amount[],
              c app.over_amount,
              d app.short_texts,
              e app.duration
            );
            """);

        assertThat(model.getColumns()).extracting(Column::getDataType, Column::getUdtName, Column::getCharacterMaximumLength, Column::getNumericPrecision, Column::getNumericScale, Column::isIsNullable)
            .containsExactly(tuple("numeric", "amount", 0, 5, 1, false), tuple("amount ARRAY", "amount", 0, 0, 0, true), tuple("USER-DEFINED", "over_amount", 0, 0, 0, true),
                tuple("hort_texts ARRAY", "short_texts", 0, 0, 0, true), tuple("INTERVAL DAY TO SECOND", "duration", 0, 6, 0, true));
        assertThat(((PostgresSnapshotModel) model).domainTypes()).containsExactly(
            new PostgresSnapshotModel.DomainType(new PostgresName("app", "amount"), "numeric", 0, 5, 1, false, "1", List.of("CHECK ((VALUE < (9)::numeric)) NOT VALID", "CHECK ((VALUE > (0)::numeric))")),
            new PostgresSnapshotModel.DomainType(new PostgresName("app", "duration"), "interval", 0, 6, 0, true, null, List.of()),
            new PostgresSnapshotModel.DomainType(new PostgresName("app", "over_amount"), "numeric", 0, 0, 0, true, null, List.of()),
            new PostgresSnapshotModel.DomainType(new PostgresName("app", "short_texts"), "_varchar", 0, 0, 0, true, null, List.of()));
        assertThat(((PostgresSnapshotModel) model).comments()).containsExactly(new PostgresSnapshotModel.Comment("app", "amount", "x"));
    }

    @Test
    void enumsAndCompositeTypesAreRead() throws IOException
    {
        PostgresSnapshotModel model = (PostgresSnapshotModel) read("""
            CREATE TYPE app.state AS ENUM ('new', 'it''s, x)', E'a\\\\b\\r', '');

            CREATE TYPE app.no_labels AS ENUM ();

            -- @array-type app.state _state_1
            CREATE TYPE app.address AS (
              street text COLLATE pg_catalog."C",
              "a, b" app.state[],
              code app.code,
              texts app.texts,
              moment time(2) without time zone,
              duration interval year to month
            );
            COMMENT ON COLUMN app.address."a, b" IS 'x';

            CREATE DOMAIN app.code AS integer NOT NULL;

            CREATE DOMAIN app.texts AS text[];
            """);

        assertThat(model.enumTypes()).containsExactly(new PostgresSnapshotModel.EnumType(new PostgresName("app", "state"), null, List.of("new", "it's, x)", "a\\b\r", "")));
        assertThat(model.compositeTypes()).hasSize(1);
        assertThat(model.compositeTypes().getFirst().attributes()).extracting(a -> a.attribute().getAttributeName(), a -> a.attribute().getDataType(), a -> a.attribute().getAttributeUdtName(),
            a -> a.attribute().getNumericPrecision(), PostgresSnapshotModel.CompositeAttribute::nullable, a -> a.attribute().getComment()).containsExactly(
                tuple("street", "text", "text", 0, true, null), tuple("a, b", "state_1 ARRAY", "state_1", 0, true, "x"), tuple("code", "integer", "code", 32, false, null),
                tuple("texts", "text[]", "texts", 0, true, null), tuple("moment", "time without time zone", "time", 0, true, null), tuple("duration", "interval", "interval", 0, true, null));
    }

    @Test
    void aViewTakesItsColumnsFromTheHeaderAndItsSelectAsItIs() throws IOException
    {
        InformationSchema model = read("""
            -- @column id integer
            -- @column "a b" character varying(5)
            CREATE VIEW app."A ""view" AS
             SELECT id,
                'x;
              -- y''"' AS "a b"
               FROM app.t;
            ALTER VIEW app."A ""view" ALTER COLUMN "a b" SET DEFAULT\s
            CASE
                WHEN true THEN 'it''s; x'
            END;
            COMMENT ON VIEW app."A ""view" IS 'a view';
            COMMENT ON COLUMN app."A ""view".id IS 'a column';

            -- @column id integer
            CREATE MATERIALIZED VIEW app.stored AS
             SELECT 1 AS id;
            CREATE UNIQUE INDEX stored_id ON app.stored USING btree (id);
            COMMENT ON MATERIALIZED VIEW app.stored IS 'stored';
            """);

        assertThat(model.getTables()).extracting(Table::getTableName, Table::getTableType, Table::getComment).containsExactly(
            tuple("A \"view", TableType.VIEW, "a view"), tuple("stored", TableType.MATERIALIZED_VIEW, "stored"));
        assertThat(model.getViews()).extracting(View::getTableName, View::getViewDefinition).containsExactly(
            tuple("A \"view", "CREATE VIEW \"A \"view\" AS  SELECT id,\n    'x;\n  -- y''\"' AS \"a b\"\n   FROM app.t;"),
            tuple("stored", "CREATE MATERIALIZED VIEW \"stored\" AS  SELECT 1 AS id;"));
        assertThat(model.getColumns()).extracting(Column::getTableName, Column::getColumnName, Column::getDataType, Column::getCharacterMaximumLength, Column::getColumnDefault, Column::getComment)
            .containsExactly(tuple("A \"view", "id", "integer", 0, null, "a column"),
                tuple("A \"view", "a b", "character varying", 5, "\nCASE\n    WHEN true THEN 'it''s; x'\nEND", null), tuple("stored", "id", "integer", 0, null, null));
        assertThat(model.getIndexes()).extracting(Index::getTableName).containsExactly("stored");
    }

    @Test
    void aMaterializedViewHasOtherTypesThanAView() throws IOException
    {
        String columns = """
            -- @column a app.amount
            -- @column b app.texts
            -- @column c timestamp(3) without time zone
            -- @column d interval year to month
            -- @column e integer[]
            -- @column f app.over_enum
            -- @column g extensions.geometry(Point,4326)
            -- @column h app.over_geometry
            """;
        InformationSchema model = read("""
            CREATE DOMAIN app.amount AS numeric(5,1) NOT NULL;

            CREATE DOMAIN app.over_enum AS other.state;

            CREATE DOMAIN app.over_geometry AS extensions.geometry;

            CREATE DOMAIN app.texts AS character varying(4)[];

            """ + columns + "CREATE VIEW app.a AS\n SELECT;\n\n" + columns + "CREATE MATERIALIZED VIEW app.b AS\n SELECT;\n");

        assertThat(model.getColumns()).filteredOn(column -> column.getTableName().equals("a"))
            .extracting(Column::getDataType, Column::getUdtSchema, Column::getUdtName, Column::getNumericPrecision, Column::isIsNullable).containsExactly(
                tuple("numeric", "app", "amount", 5, false), tuple("exts ARRAY", "app", "texts", 0, true), tuple("timestamp without time zone", "pg_catalog", "timestamp", 3, true),
                tuple("INTERVAL YEAR TO MONTH", "pg_catalog", "interval", 6, true), tuple("int4 ARRAY", "pg_catalog", "int4", 0, true), tuple("USER-DEFINED", "app", "over_enum", 0, true),
                tuple("geometry", "extensions", "geometry", 0, true), tuple("geometry", "app", "over_geometry", 0, true));
        assertThat(model.getColumns()).filteredOn(column -> column.getTableName().equals("b"))
            .extracting(Column::getDataType, Column::getUdtSchema, Column::getUdtName, Column::getNumericPrecision, Column::isIsNullable).containsExactly(
                tuple("numeric", "pg_catalog", "numeric", 5, false), tuple("varchar ARRAY", "pg_catalog", "varchar", 0, true), tuple("timestamp without time zone", "pg_catalog", "timestamp", 0, true),
                tuple("interval", "pg_catalog", "interval", 0, true), tuple("int4 ARRAY", "pg_catalog", "int4", 0, true), tuple("USER-DEFINED", "other", "state", 0, true),
                tuple("geometry", "extensions", "geometry", 0, true), tuple("USER-DEFINED", "extensions", "geometry", 0, true));
    }

    @Test
    void aPlaceholderIsNoDefinition() throws IOException
    {
        InformationSchema model = read("""
            -- @column "a, b" character varying(5)[]
            -- @column c app."T"
            CREATE VIEW app.v AS
            /* body not dumped */
            SELECT
              NULL::character varying(5)[] AS "a, b",
              NULL::app."T" AS c
            WHERE false;

            -- @no-columns
            CREATE VIEW app.w AS
            /* body not dumped */
            SELECT
            WHERE false;
            """);

        assertThat(model.getViews()).isEmpty();
        assertThat(model.getTables()).extracting(Table::getTableName).containsExactly("v", "w");
    }

    @Test
    void aViewTheReaderCannotReadFails()
    {
        String column = "-- @column a integer\n";
        assertError("CREATE VIEW app.v AS\n SELECT 1;\n", "schema.sql:1: the columns of the view app.v are unknown. Dump it with a -- @column header per column");
        assertError(column + "-- @no-columns\nCREATE VIEW app.v AS\n SELECT;\n", "schema.sql:3: the view app.v has both a -- @no-columns and a -- @column header");
        assertError(column + column + "CREATE VIEW app.v AS\n SELECT 1;\n", "schema.sql:2: the view has the column a twice");
        assertError("-- @column a integer NOT NULL\nCREATE VIEW app.v AS\n SELECT 1;\n", "schema.sql:1: expected nothing more, got NOT");
        assertError("-- @column a\nCREATE VIEW app.v AS\n SELECT 1;\n", "schema.sql:1: expected a type, got the end");
        assertError("-- @no-columns x\nCREATE VIEW app.v AS\n SELECT;\n", "schema.sql:1: expected nothing more, got x");
        assertError(column + "CREATE VIEW app.v (a) AS\n SELECT 1;\n", "schema.sql:2: expected AS, got (");
        assertError(column + "CREATE VIEW app.v AS SELECT 1;\n", "schema.sql:2: expected a line break and the view's select after AS");
        assertError(column + "CREATE VIEW app.v AS\n/* body not dumped */\nSELECT\n  NULL::text AS a\nWHERE false;\n", "schema.sql:2: the select of the view app.v, which stands for the one left out");
        assertError(column + "CREATE TABLE app.t (\n  a integer\n);\n", "schema.sql:1: the header @column does not belong above this statement");
        assertError(column + "CREATE VIEW app.v AS\n SELECT 1;\nALTER VIEW app.v ALTER COLUMN b SET DEFAULT 1;\n", "schema.sql:4: no statement above this one creates the column b of app.v");
        assertError("CREATE TABLE app.t (\n  a integer\n);\nALTER VIEW app.t ALTER COLUMN a SET DEFAULT 1;\n", "schema.sql:4: no statement above this one creates the view app.t");
        assertError("CREATE TABLE app.t ();\nCOMMENT ON VIEW app.t IS 'x';\n", "schema.sql:2: no statement above this one creates the view app.t");
        assertError(column + "CREATE VIEW app.v AS\n SELECT 1;\nCOMMENT ON TABLE app.v IS 'x';\n", "schema.sql:4: no statement above this one creates the table app.v");
        assertError(column + "CREATE VIEW app.v AS\n SELECT 1;\nCREATE INDEX i ON app.v USING btree (a);\n", "schema.sql:4: no statement above this one creates the table app.v");
        assertError(column + "CREATE VIEW app.v AS\n SELECT 1;\n\nCREATE TYPE app.v AS ();\n", "app.v is defined twice: schema.sql:2 and schema.sql:5");
    }

    @Test
    void aDamagedViewFails()
    {
        String view = "-- @column a integer\nCREATE VIEW app.v AS\n";
        assertError(view + "SELECT 1 AS a;\n", "schema.sql:3: expected a view's select as PostgreSQL prints it, with a space or a parenthesis at its start");
        assertError(view + "/* body not dumpd */\nSELECT\n  NULL::integer AS a\nWHERE false;\n", "schema.sql:3: expected a view's select as PostgreSQL prints it");
        assertError(view + " /* body not dumped */\nSELECT\n  NULL::integer AS a\nWHERE false;\n", "schema.sql:3: expected no comment in a view's select");
        assertError(view + " SELECT '--' AS a,\n    1 -- b\n;\n", "schema.sql:4: expected no comment in a view's select");
        assertError(view + "<<<<<<< HEAD\n SELECT 1 AS a;\n", "schema.sql:3: this line starts inside the statement of line 2, which has no ; at its end");
        assertError(view + " SELECT 1 AS a\n=======\n SELECT 2 AS a;\n", "schema.sql:4: this line starts inside the statement of line 2");
        assertError(view + " SELECT 1 AS a\n\n-- @column a integer\nCREATE VIEW app.w AS\n SELECT 1 AS a;\n", "schema.sql:5: this line starts inside the statement of line 2");
        assertError(view + " SELECT 1 AS a\nCOMMENT ON VIEW app.v IS 'x';\n", "schema.sql:4: this line starts inside the statement of line 2");
    }

    @Test
    void theOutputOfPgDumpFails()
    {
        assertError("--\n-- PostgreSQL database dump\n--\n\n\\restrict abc\n\nSET statement_timeout = 0;\n", "schema.sql:1: this is the output of pg_dump, which the reader does not read. Write the snapshot with");
        assertError("--\r\n-- PostgreSQL database cluster dump\r\n--\r\n", "schema.sql:1: this is the output of pg_dump");
        assertError("SET statement_timeout = 0;\n", "schema.sql:1: expected a statement of a snapshot, which starts with CREATE");
    }

    @Test
    void aStatementWithoutItsEndFails()
    {
        assertError("CREATE TABLE app.t (\n  a integer\n) PARTITION BY LIST (a)\n\nCREATE TABLE app.u ();\n", "schema.sql:5: this line starts inside the statement of line 1");
        assertError("CREATE DOMAIN app.a AS integer\n  DEFAULT 1\n\nCREATE DOMAIN app.b AS integer;\n", "schema.sql:4: this line starts inside the statement of line 1");
        assertError("CREATE TABLE app.t (\n  a integer\n);\nCREATE INDEX i ON app.t USING btree (a) WHERE (a > 0)\nALTER TABLE ONLY app.p ATTACH PARTITION app.t DEFAULT;\n",
            "schema.sql:5: this line starts inside the statement of line 4");
    }

    @Test
    void whatIsThereTwiceFails()
    {
        String twice = ": a statement above this one comments the same object";
        assertError("CREATE SCHEMA app;\nCOMMENT ON SCHEMA app IS 'x';\nCOMMENT ON SCHEMA app IS 'x';\n", "schema.sql:3" + twice);
        assertError("CREATE TYPE app.t AS ENUM ();\nCOMMENT ON TYPE app.t IS 'x';\nCOMMENT ON TYPE app.t IS 'y';\n", "schema.sql:3" + twice);
        assertError("CREATE TYPE app.t AS (\n  a integer\n);\nCOMMENT ON TYPE app.t IS 'x';\nCOMMENT ON COLUMN app.t.a IS 'x';\nCOMMENT ON TYPE app.t IS 'y';\n", "schema.sql:6" + twice);
        assertError("CREATE TYPE app.t AS (\n  a integer\n);\nCOMMENT ON COLUMN app.t.a IS 'x';\nCOMMENT ON COLUMN app.t.a IS 'x';\n", "schema.sql:5" + twice);
        assertError("CREATE DOMAIN app.t AS integer;\nCOMMENT ON DOMAIN app.t IS 'x';\nCOMMENT ON DOMAIN app.t IS 'y';\n", "schema.sql:3" + twice);
        assertError("CREATE SEQUENCE app.s AS integer START 1 INCREMENT 1 MINVALUE 1 MAXVALUE 2;\nCOMMENT ON SEQUENCE app.s IS 'x';\nCOMMENT ON SEQUENCE app.s IS 'y';\n", "schema.sql:3" + twice);
        assertError("CREATE TABLE app.t (\n  a integer\n);\nCOMMENT ON TABLE app.t IS 'x';\nCOMMENT ON FOREIGN TABLE app.t IS 'y';\n", "schema.sql:5" + twice);
        assertError("CREATE TABLE app.t (\n  a integer\n);\nCOMMENT ON COLUMN app.t.a IS 'x';\nCOMMENT ON COLUMN app.t.a IS 'y';\n", "schema.sql:5" + twice);
        String view = "-- @column a integer\nCREATE VIEW app.v AS\n SELECT 1 AS a;\n";
        assertError(view + "COMMENT ON VIEW app.v IS 'x';\nCOMMENT ON VIEW app.v IS 'y';\n", "schema.sql:5" + twice);
        assertError(view.replace("CREATE VIEW", "CREATE MATERIALIZED VIEW") + "COMMENT ON MATERIALIZED VIEW app.v IS 'x';\nCOMMENT ON MATERIALIZED VIEW app.v IS 'y';\n", "schema.sql:5" + twice);
        assertError(view + "ALTER VIEW app.v ALTER COLUMN a SET DEFAULT 1;\nALTER VIEW app.v ALTER COLUMN a SET DEFAULT 2;\n",
            "schema.sql:5: a statement above this one sets the default of the column a of app.v already");
    }

    @Test
    void typesNoDatabaseCanHoldFail()
    {
        assertError("CREATE TYPE app.t AS ENUM ('a',\n  'a');\n", "schema.sql:2: the enum has the label a twice");
        assertError("CREATE TYPE app.t AS ENUM ('a' 'b');\n", "schema.sql:1: expected nothing more, got 'b'");
        assertError("CREATE TYPE app.t AS ENUM (a);\n", "schema.sql:1: expected a string, got a");
        assertError("CREATE TYPE app.t AS ENUM ('a') x;\n", "schema.sql:1: expected nothing more, got x");
        assertError("CREATE TYPE app.t AS TABLE (a integer);\n", "schema.sql:1: expected ENUM, RANGE or the attributes in parentheses, got TABLE");
        assertError("CREATE TYPE app.t AS RANGE (COLLATION = x);\n", "schema.sql:1: expected SUBTYPE =, got COLLATION");
        assertError("CREATE TYPE app.t AS RANGE (SUBTYPE = integer, MULTIRANGE_TYPE_NAME = app.t);\n", "app.t is defined twice: schema.sql:1 and schema.sql:1");
        assertError("CREATE TYPE app.t AS RANGE (SUBTYPE = integer, CANONICAL = x);\n", "schema.sql:1: expected MULTIRANGE_TYPE_NAME =, got CANONICAL");
        assertError("CREATE TYPE app.t AS (\n  a integer,\n  a text\n);\n", "schema.sql:3: the type has the attribute a twice");
        assertError("CREATE TYPE app.t AS (\n  a integer NOT NULL\n);\n", "schema.sql:2: expected nothing more, got NOT");
        assertError("CREATE TYPE app.t AS ();\n\nCREATE TABLE app.t ();\n", "app.t is defined twice: schema.sql:1 and schema.sql:3");
        assertError("CREATE DOMAIN app.t AS integer;\nCREATE TYPE app.t AS ENUM ();\n", "app.t is defined twice: schema.sql:1 and schema.sql:2");
        assertError("CREATE DOMAIN app.t AS integer\n  CONSTRAINT c CHECK ((VALUE > 0))\n  CONSTRAINT c CHECK ((VALUE > 1));\n", "schema.sql:3: the domain has two constraints with the name c");
        assertError("CREATE DOMAIN app.t AS integer\n  CONSTRAINT c CHECK ((VALUE > 0)) NOT NULL;\n", "schema.sql:2: expected nothing more, got NOT");
        assertError("CREATE DOMAIN app.t AS integer\n  DEFAULT 1 NOT NULL;\n", "schema.sql:2: expected nothing after the default, got NOT");
        assertError("CREATE DOMAIN app.a AS app.b;\n\nCREATE DOMAIN app.b AS app.a;\n", "schema.sql:1: the domain app.a is based on itself");
        assertError("COMMENT ON TYPE app.t IS 'x';\n", "schema.sql:1: no statement above this one creates the type app.t");
        assertError("CREATE TYPE app.t AS ();\nCOMMENT ON DOMAIN app.t IS 'x';\n", "schema.sql:2: no statement above this one creates the domain app.t");
        assertError("CREATE TYPE app.t AS ();\nCOMMENT ON COLUMN app.t.a IS 'x';\n", "schema.sql:2: no statement above this one creates the attribute a of app.t");
        assertError("-- @not-generated x\nCREATE DOMAIN app.t AS integer;\n", "schema.sql:1: expected nothing more, got x");
        assertError("-- @not-generated\n-- @not-generated\nCREATE DOMAIN app.t AS integer;\n", "schema.sql:2: the header is there twice");
        assertError("-- @array-type app.x a\n-- @array-type app.x b\nCREATE TYPE app.t AS ();\n", "schema.sql:2: the arrays of app.x have another type in a header above this one");
        assertError("-- @array-type x\nCREATE TYPE app.t AS ();\n", "schema.sql:1: expected the name with its schema, x and a dot, got the end");
        assertError("-- @not-generated\nCREATE TYPE app.t AS ENUM ();\n", "schema.sql:1: the header @not-generated does not belong above this statement");
    }

    @Test
    void routinesAreNamedByTheTypesOfTheirArguments()
    {
        String sql = """
            -- @overload 1
            CREATE FUNCTION app."F (x"(a integer DEFAULT (1 + 2), INOUT "b,c" text, VARIADIC timestamp with time zone[], OUT x app.state) RETURNS record LANGUAGE sql AS $$x$$;
            COMMENT ON FUNCTION app."F (x"(integer, text, timestamp with time zone[]) IS 'x';

            CREATE FUNCTION app.double(double precision, double double precision, app.language) RETURNS TABLE(x integer)
             LANGUAGE sql
            AS $function$x$function$;

            -- @returns integer
            CREATE AGGREGATE app.row_count(*) (SFUNC = pg_catalog.int8inc, STYPE = bigint);
            """;

        assertThat(PostgresDdlReader.statements("schema.sql", sql)).extracting(SnapshotStatement::qualifiedName).containsExactly(
            "app.F (x(integer, text, timestamp with time zone[])", "app.F (x(integer, text, timestamp with time zone[])", "app.double(double precision, double precision, app.language)", "app.row_count(*)");
    }

    @Test
    void routinesAreRead() throws IOException
    {
        PostgresSnapshotModel model = (PostgresSnapshotModel) read("""
            -- @overload 2
            CREATE FUNCTION app.f(double double precision, timestamp with time zone, b app.state[] DEFAULT 'x, y'::app.state[]) RETURNS app.language LANGUAGE plpgsql AS $$x$$;

            -- @overload 1
            CREATE PROCEDURE app.f(a integer, OUT a integer)
             LANGUAGE sql
            AS $procedure$x$procedure$;
            """);

        assertThat(model.databaseRoutines()).extracting(PostgresSnapshotModel.Routine::overload, PostgresSnapshotModel.Routine::procedure).containsExactly(tuple(1, true), tuple(2, false));
        assertThat(model.databaseRoutines().getFirst().parameters()).extracting(PostgresSnapshotModel.Parameter::name, PostgresSnapshotModel.Parameter::mode, PostgresSnapshotModel.Parameter::overload)
            .containsExactly(tuple("a", InOutDefinition.IN, "1"), tuple("a", InOutDefinition.OUT, "2"));
        assertThat(model.databaseRoutines().get(1).returnType()).isEqualTo(new PostgresSnapshotModel.RoutineType("USER-DEFINED", 0, "app", "language"));
        assertThat(model.databaseRoutines().get(1).parameters()).extracting(PostgresSnapshotModel.Parameter::name, PostgresSnapshotModel.Parameter::type, PostgresSnapshotModel.Parameter::defaultValue)
            .containsExactly(
                tuple("double", new PostgresSnapshotModel.RoutineType("double precision", 0, "pg_catalog", "float8"), null),
                tuple(null, new PostgresSnapshotModel.RoutineType("timestamp with time zone", 6, "pg_catalog", "timestamptz"), null),
                tuple("b", new PostgresSnapshotModel.RoutineType("state ARRAY", 0, "app", "state"), "'x, y'::app.state[]"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        // parameter | mode | name | type | default
        "text | IN | | text |",
        "text DEFAULT 'x' | IN | | text | 'x'",
        "a text DEFAULT 'x' | IN | a | text | 'x'",
        "\"char\" DEFAULT 'x' | IN | | \"char\" | 'x'",
        "\"any\" | IN | | \"any\" |",
        "double precision DEFAULT 1 | IN | | double precision | 1",
        "double double precision DEFAULT 1 | IN | double | double precision | 1",
        "timestamp with time zone DEFAULT now() | IN | | timestamp with time zone | now()",
        "app.state DEFAULT 'x'::app.state | IN | | app.state | 'x'::app.state",
        "a app.\"default\" DEFAULT 'x' | IN | a | app.\"default\" | 'x'",
        "app.language[] DEFAULT ARRAY['DEFAULT'] | IN | | app.language[] | ARRAY['DEFAULT']",
        "\"default\" text DEFAULT 'x' | IN | default | text | 'x'",
        "\"default\" app.x | IN | default | app.x |",
        "OUT text | OUT | | text |",
        "OUT \"out\" text | OUT | out | text |",
        "\"out\" text DEFAULT 'x' | IN | out | text | 'x'",
        "INOUT integer DEFAULT 3 | INOUT | | integer | 3",
        "INOUT a integer DEFAULT 3 | INOUT | a | integer | 3",
        "VARIADIC integer[] DEFAULT '{}'::integer[] | IN | | integer[] | '{}'::integer[]",
        "VARIADIC a integer[] DEFAULT '{}'::integer[] | IN | a | integer[] | '{}'::integer[]",
        "VARIADIC \"any\" | IN | | \"any\" |",
        "\"variadic\" integer[] | IN | variadic | integer[] |",
    })
    void aParameterHasAModeANameATypeAndADefault(String parameter, PostgresParameter.Mode mode, String name, String type, String defaultValue)
    {
        assertThat(PostgresParameter.parseAll(new PostgresTokens(parameter))).singleElement()
            .extracting(PostgresParameter::mode, PostgresParameter::name, PostgresParameter::typeText, PostgresParameter::defaultValue).containsExactly(mode, name, type, defaultValue);
    }

    @Test
    void theBodyOfARoutineIsNotRead() throws IOException
    {
        PostgresSnapshotModel model = (PostgresSnapshotModel) read("""
            CREATE FUNCTION app.a() RETURNS integer
             LANGUAGE plpgsql
             SET search_path TO 'public', 'pg_temp'
            AS $functionx$
            CREATE TABLE x; it's "open $function$ $$ /*$body$*/
            <<<<<<< HEAD
            -- @overload 7
            $functionx$;

            CREATE FUNCTION app.b() RETURNS integer
             LANGUAGE sql
            /*$body1$*/
            BEGIN ATOMIC
             SELECT 'a;
            CREATE TABLE x;
            >>>>>>> /*$body$*/';
            END
            /*$body1$*/;

            CREATE FUNCTION app.c() RETURNS integer
             LANGUAGE c
            AS '$libdir/x', $function$y$function$;
            """);

        assertThat(model.databaseRoutines()).extracting(routine -> routine.name().name()).containsExactly("a", "b", "c");
    }

    @Test
    void aRoutineTheReaderCannotReadFails()
    {
        String end = " LANGUAGE sql AS $$x$$;\n";
        assertError("CREATE FUNCTION app.f() RETURNS integer LANGUAGE sql AS $f$x;\n", "schema.sql:1: the $f$ here is not closed");
        assertError("CREATE FUNCTION app.f() RETURNS integer LANGUAGE sql\n/*$body$*/ RETURN 1;\n", "schema.sql:2: the /*$body$*/ here is not closed");
        // The body's end is missing, so the next function's start ends it.
        assertError("CREATE FUNCTION app.f() RETURNS integer LANGUAGE sql AS $$x;\n\nCREATE FUNCTION app.g() RETURNS integer LANGUAGE sql AS $$y$$;\n", "schema.sql:3: expected nothing more, got y$$");
        assertError("CREATE FUNCTION app.f() RETURNS integer LANGUAGE sql AS $$x$$\n\nCREATE FUNCTION app.g() RETURNS integer" + end, "schema.sql:3: this line starts inside the statement of line 1");
        assertError("CREATE FUNCTION app.f() RETURNS integer LANGUAGE sql;\n", "schema.sql:1: expected the body of the routine in dollar quotes, got the end");
        assertError("CREATE FUNCTION app.f() RETURNS integer LANGUAGE sql AS $$x$$ STABLE;\n", "schema.sql:1: expected nothing more, got STABLE");
        assertError("CREATE FUNCTION app.f()" + end, "schema.sql:1: expected RETURNS, got LANGUAGE");
        assertError("CREATE FUNCTION app.f() RETURNS integer AS $$x$$;\n", "schema.sql:1: expected a name, got $$x$$");
        assertError("CREATE FUNCTION app.f() RETURNS SETOF" + end, "schema.sql:1: expected a type");
        assertError("CREATE FUNCTION app.f() RETURNS TABLE(integer)" + end, "schema.sql:1: expected the name and the type of a column");
        assertError("CREATE FUNCTION app.f(\n  a integer,\n  a text) RETURNS integer" + end, "schema.sql:3: the parameter a is there twice");
        assertError("CREATE FUNCTION app.f(INOUT a integer, a text) RETURNS integer" + end, "schema.sql:1: the parameter a is there twice");
        assertError("CREATE FUNCTION app.f(OUT a integer) RETURNS TABLE(a text)" + end, "schema.sql:1: the parameter a is there twice");
        assertError("CREATE FUNCTION app.f(a b c) RETURNS integer" + end, "schema.sql:1: the reader does not know the type b c");
        assertError("CREATE FUNCTION app.f(a integer NOT NULL) RETURNS integer" + end, "schema.sql:1: the reader does not know the type integer not");
        assertError("CREATE FUNCTION app.f(a integer) RETURNS integer" + end + "CREATE FUNCTION app.f(b integer) RETURNS text" + end, "app.f(integer) is defined twice: schema.sql:1 and schema.sql:2");
        assertError("CREATE FUNCTION app.f(a integer) RETURNS integer" + end + "CREATE FUNCTION app.f() RETURNS text" + end, "schema.sql:2: there are other routines with the name app.f, so it needs a -- @overload header");
        assertError("-- @overload 1\nCREATE FUNCTION app.f(a integer) RETURNS integer" + end + "-- @overload 1\nCREATE FUNCTION app.f() RETURNS text" + end,
            "schema.sql:2: another routine with the name app.f has the header -- @overload 1 too");
        assertError("-- @overload 1\nCREATE FUNCTION app.f(a integer) RETURNS SETOF integer" + end + "-- @overload 2\nCREATE FUNCTION app.f() RETURNS SETOF text" + end,
            "schema.sql:4: of the functions with the name app.f that return rows, exactly one needs a -- @table header, not 0");
        assertError("-- @overload 1\n-- @table\nCREATE FUNCTION app.f(a integer) RETURNS SETOF integer" + end + "-- @overload 2\n-- @table\nCREATE FUNCTION app.f() RETURNS SETOF text" + end,
            "schema.sql:3: of the functions with the name app.f that return rows, exactly one needs a -- @table header, not 2");
        assertError("-- @table 1\nCREATE FUNCTION app.f() RETURNS SETOF integer" + end, "schema.sql:1: expected nothing more, got 1");
        assertError("CREATE TYPE app.f AS RANGE (SUBTYPE = integer);\nCREATE FUNCTION app.f(a date) RETURNS integer" + end, "schema.sql:2: there are other routines with the name app.f");
        assertError("-- @overload x\nCREATE FUNCTION app.f() RETURNS integer" + end, "schema.sql:1: expected a number, got x");
        assertError("-- @overload 1\n-- @overload 2\nCREATE FUNCTION app.f() RETURNS integer" + end, "schema.sql:2: the header is there twice");
        assertError("-- @table\nCREATE FUNCTION app.f() RETURNS integer" + end, "schema.sql:1: the header @table does not belong above a function that does not return rows");
        assertError("-- @returns integer\nCREATE FUNCTION app.f() RETURNS integer" + end, "schema.sql:1: the header @returns does not belong above this statement");
        assertError("-- @overload 1\nCREATE TABLE app.f ();\n", "schema.sql:1: the header @overload does not belong above this statement");
        assertError("CREATE AGGREGATE app.f(integer) (SFUNC = x, STYPE = y);\n", "schema.sql:1: what the aggregate app.f returns is unknown");
        assertError("CREATE AGGREGATE app.f(integer);\n", "schema.sql:1: expected (, got the end");
        assertError("COMMENT ON FUNCTION app.f(integer) IS 'x';\n", "schema.sql:1: no statement above this one creates the function app.f(integer)");
        assertError("CREATE PROCEDURE app.f()" + end + "COMMENT ON FUNCTION app.f() IS 'x';\n", "schema.sql:2: no statement above this one creates the function app.f()");
    }

    @Test
    void aFunctionReturnsTheColumnsOfATypeThatIsNotGenerated() throws IOException
    {
        PostgresSnapshotModel model = (PostgresSnapshotModel) read("""
            -- @not-generated
            CREATE TABLE other.place (
              id integer NOT NULL DEFAULT nextval('other.place_id_seq'::regclass),
              name character varying(5)
            );

            CREATE TABLE app.t (
              a integer,
              CONSTRAINT f FOREIGN KEY (a) REFERENCES other.place(id)
            );

            CREATE FUNCTION app.places() RETURNS SETOF other.place LANGUAGE sql AS $$x$$;
            """);

        assertThat(model.getTables()).extracting(Table::getTableName).containsExactly("t");
        assertThat(model.getSchemata()).extracting(Schema::getSchemaName).containsExactly("app");
        assertThat(model.tableFunctions()).singleElement().satisfies(function -> assertThat(function.columns())
            .extracting(Column::getColumnName, Column::isIsNullable, Column::isIsIdentity, Column::getCharacterMaximumLength).containsExactly(tuple("id", false, true, 0), tuple("name", true, null, 5)));
    }

    @Test
    void whatNoDatabaseCanHoldFails()
    {
        assertError("CREATE TABLE app.t (\n  a integer,\n  b integer,\n  a text\n);\n", "schema.sql:4: the table has the column a twice");
        assertError("CREATE TABLE app.t (\n  a integer,\n  CONSTRAINT c UNIQUE (a),\n  CONSTRAINT c CHECK ((a > 0))\n);\n", "schema.sql:4: the table has two constraints with the name c");
        assertError("CREATE TABLE app.t (\n  a integer,\n  CONSTRAINT c EXCLUDE USING gist (a WITH =),\n  CONSTRAINT c CHECK ((a > 0))\n);\n", "schema.sql:4: the table has two constraints with the name c");
        assertError("-- @constraint c FOREIGN KEY (a) REFERENCES app.u(a)\nCREATE TABLE app.t (\n  a integer,\n  CONSTRAINT c UNIQUE (a)\n);\n",
            "schema.sql:1: the table has two constraints with the name c");
        assertError("CREATE TABLE app.t (\n  a integer\n);\nCREATE INDEX i ON app.t USING btree (a);\nCREATE INDEX i ON app.t USING btree (a);\n", "app.i is defined twice: schema.sql:4 and schema.sql:5");
        assertError("CREATE TABLE app.t (\n  a integer\n);\nCREATE INDEX i ON app.t USING btree (a);\n\nCREATE TABLE app.u (\n  a integer\n);\nCREATE INDEX i ON app.u USING btree (a);\n",
            "app.i is defined twice: schema.sql:4 and schema.sql:9");
        assertError("CREATE TABLE app.t (\n  a integer,\n  CONSTRAINT k PRIMARY KEY (a, b)\n);\n", "schema.sql:3: the table has no column b");
        assertError("CREATE TABLE app.t (\n  a integer,\n  CONSTRAINT k PRIMARY KEY (a, a)\n);\n", "schema.sql:3: the column a is there twice");
        assertError("CREATE TABLE app.t (\n  a integer,\n  CONSTRAINT f FOREIGN KEY (a, a) REFERENCES app.u(x, x)\n);\n", "schema.sql:3: the column x is there twice");
        assertError("CREATE TABLE app.t (\n  a integer,\n  b integer,\n  CONSTRAINT k PRIMARY KEY (a),\n  CONSTRAINT l PRIMARY KEY (b)\n);\n", "schema.sql:5: the table has two primary keys");
        assertError("CREATE TABLE app.t (\n  a integer,\n  CONSTRAINT k UNIQUE (a) INCLUDE (b)\n);\n", "schema.sql:3: the table has no column b");
        assertError("CREATE TABLE app.t (\n  a integer,\n  CONSTRAINT f FOREIGN KEY (b) REFERENCES app.u(id)\n);\n", "schema.sql:3: the table has no column b");
        assertError("-- @constraint f FOREIGN KEY (b) REFERENCES app.u(id)\nCREATE TABLE app.t (\n  a integer\n);\n", "schema.sql:1: the table has no column b");
        assertError("CREATE TABLE app.t (\n  a integer\n);\nCREATE INDEX i ON app.t USING btree (a, b DESC);\n", "schema.sql:4: the table has no column b");
        assertError("CREATE TABLE app.t (\n  a integer\n);\nCREATE INDEX i ON app.t USING btree (a) INCLUDE (b);\n", "schema.sql:4: the table has no column b");
        assertError("CREATE TABLE app.t (\n  a integer,\n  CONSTRAINT f FOREIGN KEY (a) REFERENCES app.u(id, x)\n);\n", "schema.sql:3: the foreign key f has 1 columns and references 2");
        assertError("CREATE TABLE app.t (\n  a integer,\n  CONSTRAINT k UNIQUE (a),\n  CONSTRAINT f FOREIGN KEY (a)\n    REFERENCES app.t(b)\n);\n", "schema.sql:4: the foreign key f references the column b, which app.t does not have");
        assertError("CREATE TABLE app.t (\n  a integer,\n  b integer,\n  CONSTRAINT k UNIQUE (a, b),\n  CONSTRAINT f FOREIGN KEY (a) REFERENCES app.t(b)\n);\n",
            "schema.sql:5: the foreign key f references [b], which are the columns of no key and no unique index of app.t");
        assertError("\n-- @references g k\nCREATE TABLE app.t (\n  a integer,\n  CONSTRAINT k UNIQUE (a),\n  CONSTRAINT f FOREIGN KEY (a) REFERENCES app.t(a)\n);\n", "schema.sql:2: the table has no foreign key g");
        assertError("-- @references f k\n-- @references f l\nCREATE TABLE app.t (\n  a integer,\n  CONSTRAINT f FOREIGN KEY (a) REFERENCES app.t(a)\n);\n",
            "schema.sql:2: a header above this one names the index of the foreign key f already");
        assertError("-- @references f gone\nCREATE TABLE app.t (\n  a integer,\n  CONSTRAINT k UNIQUE (a),\n  CONSTRAINT f FOREIGN KEY (a) REFERENCES app.t(a)\n);\n",
            "schema.sql:5: the header of the foreign key f names the index gone, which app.t does not have");
    }

    @Test
    void wordsTheReaderDoesNotKnowFail()
    {
        assertError("CREATE TABLE app.t (\n  a integer,\n  CONSTRAINT f FOREIGN KEY (a) REFERENCES app.u(id) ON DELET CASCADE\n);\n", "schema.sql:3: expected nothing more, got ON");
        assertError("CREATE TABLE app.t (\n  a integer,\n  CONSTRAINT f FOREIGN KEY (a) REFERENCES app.u(id) ON DELETE CASCADE ON DELETE RESTRICT\n);\n", "schema.sql:3: expected nothing more, got ON");
        assertError("CREATE TABLE app.t (\n  a integer,\n  CONSTRAINT k UNIQUE (a) DEFERABLE\n);\n", "schema.sql:3: expected nothing more, got DEFERABLE");
        assertError("CREATE TABLE app.t (\n  a integer,\n  CONSTRAINT c CHECK ((a > 0)) NOT VALIDATED\n);\n", "schema.sql:3: expected nothing more, got NOT");
        assertError("CREATE TABLE app.t (\n  a integer\n);\nCREATE INDEX i ON app.t USING btree (a) WERE (a > 0);\n", "schema.sql:4: expected nothing more, got WERE");
        assertError("CREATE TABLE app.t (\n  a integer DEFAULT 1 NOT NULL\n);\n", "schema.sql:2: expected nothing after the default, got NOT");
        assertError("CREATE TABLE app.t (\n  a integer DEFAULT 1 DEFAULT 2\n);\n", "schema.sql:2: expected nothing after the default, got DEFAULT");
        assertError("CREATE TABLE app.t (\n  a integer DEFAULT generated(1) GENERATED ALWAYS AS IDENTITY\n);\n", "schema.sql:2: expected nothing after the default, got GENERATED");
        assertError("CREATE TABLE app.t (\n  a integer DEFAULT\n);\n", "schema.sql:2: expected an expression, got the end");
    }

    @Test
    void aDefaultCanHoldTheWordsOfColumnAttributesInParenthesesAndQuotes() throws IOException
    {
        String expression = "CASE WHEN (NOT (a IS NOT NULL)) THEN generated('NOT NULL'::text) ELSE \"check\"(ARRAY[(x COLLATE \"C\")]) END";

        assertThat(read("CREATE TABLE app.t (\n  a integer DEFAULT " + expression + "\n);\n").getColumns().getFirst().getColumnDefault()).isEqualTo(expression);
    }

    @Test
    void aSchemaATypeAndAFunctionCanHaveTheNameGenerated() throws IOException
    {
        InformationSchema model = read("""
            CREATE TABLE app.t (
              a app.generated DEFAULT 'a'::app.generated,
              b app.generated[] GENERATED ALWAYS AS (x) STORED,
              c generated.kind NOT NULL DEFAULT generated.f(),
              generated bigint GENERATED BY DEFAULT AS IDENTITY
            );
            """);

        assertThat(model.getColumns()).extracting(Column::getUdtSchema, Column::getUdtName, Column::getColumnDefault, Column::getGenerationExpression).containsExactly(
            tuple("app", "generated", "'a'::app.generated", null), tuple("app", "generated", null, "x"), tuple("generated", "kind", "generated.f()", null), tuple("pg_catalog", "int8", null, null));
        assertThat(model.getColumns().getLast().getIdentityGeneration()).isEqualTo(IdentityGeneration.BY_DEFAULT);
    }

    @Test
    void aColumnCanRepeatWherePostgresLetsIt() throws IOException
    {
        InformationSchema model = read("""
            CREATE TABLE app.k (
              x integer,
              y integer,
              CONSTRAINT k_key UNIQUE (x, y) INCLUDE (y, y)
            );
            CREATE INDEX k_index ON app.k USING btree (x) INCLUDE (y, y);

            CREATE TABLE app.t (
              a integer,
              CONSTRAINT fk FOREIGN KEY (a, a) REFERENCES app.k(x, y)
            );
            """);

        assertThat(model.getKeyColumnUsages()).filteredOn(usage -> usage.getConstraintName().equals("fk"))
            .extracting(KeyColumnUsage::getColumnName, KeyColumnUsage::getPositionInUniqueConstraint).containsExactly(tuple("a", 1), tuple("a", 2));
    }

    @Test
    void aColumnCanHaveTheNamePeriod() throws IOException
    {
        InformationSchema model = read("""
            CREATE TABLE app.a (
              period tstzrange,
              without tstzrange,
              CONSTRAINT a_key UNIQUE (without, period WITHOUT OVERLAPS)
            );

            CREATE TABLE app.b (
              x tstzrange,
              period tstzrange,
              CONSTRAINT fk FOREIGN KEY (x, PERIOD period) REFERENCES app.a(without, PERIOD period)
            );

            CREATE TABLE app.c (
              x tstzrange,
              without tstzrange,
              CONSTRAINT c_key UNIQUE (x, without WITHOUT OVERLAPS),
              CONSTRAINT c_fk FOREIGN KEY (x, PERIOD without) REFERENCES app.c(x, PERIOD without)
            );
            """);

        assertThat(model.getKeyColumnUsages()).extracting(KeyColumnUsage::getConstraintName, KeyColumnUsage::getColumnName).containsExactly(
            tuple("a_key", "without"), tuple("a_key", "period"), tuple("fk", "x"), tuple("fk", "period"), tuple("c_key", "x"), tuple("c_key", "without"), tuple("c_fk", "x"), tuple("c_fk", "without"));
    }

    private void assertError(String sql, String message)
    {
        assertThatThrownBy(() -> read(sql)).isInstanceOf(PostgresDdlException.class).hasMessageStartingWith(message);
    }

    private InformationSchema read(String sql) throws IOException
    {
        write("schema.sql", sql);
        return PostgresDdlReader.read(dir.resolve("schema.sql")).informationSchema();
    }

    private void write(String file, String sql) throws IOException
    {
        Files.writeString(dir.resolve(file), sql);
    }
}
