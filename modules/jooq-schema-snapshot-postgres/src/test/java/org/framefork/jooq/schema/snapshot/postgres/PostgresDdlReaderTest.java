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
        assertError("CREATE SCHEMA app;\n\nDROP TABLE app.t;\n", "schema.sql:3: expected a statement of a snapshot, which starts with CREATE, ALTER TABLE ONLY or COMMENT ON, got DROP");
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
            -- @array-type _state_1
            CREATE TYPE app.state AS ENUM ('new', 'it''s, x)', E'a\\\\b\\r', '');

            CREATE TYPE app.no_labels AS ENUM ();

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
    void typesNoDatabaseCanHoldFail()
    {
        assertError("CREATE TYPE app.t AS ENUM ('a',\n  'a');\n", "schema.sql:2: the enum has the label a twice");
        assertError("CREATE TYPE app.t AS ENUM ('a' 'b');\n", "schema.sql:1: expected nothing more, got 'b'");
        assertError("CREATE TYPE app.t AS ENUM (a);\n", "schema.sql:1: expected a string, got a");
        assertError("CREATE TYPE app.t AS ENUM ('a') x;\n", "schema.sql:1: expected nothing more, got x");
        assertError("CREATE TYPE app.t AS RANGE (SUBTYPE = integer);\n", "schema.sql:1: expected ENUM or the attributes in parentheses, got RANGE");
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
        assertError("-- @array-type a\n-- @array-type b\nCREATE TYPE app.t AS ();\n", "schema.sql:2: expected one name of the array type");
        assertError("-- @not-generated\nCREATE TYPE app.t AS ();\n", "schema.sql:1: the header @not-generated does not belong above this statement");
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
