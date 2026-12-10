package org.framefork.jooq.schema.snapshot;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.jooq.codegen.GenerationTool;
import org.jooq.codegen.JavaGenerator;
import org.jooq.meta.jaxb.Configuration;
import org.jooq.meta.jaxb.Database;
import org.jooq.meta.jaxb.Generate;
import org.jooq.meta.jaxb.Generator;
import org.jooq.meta.jaxb.Logging;
import org.jooq.meta.jaxb.Property;
import org.jooq.meta.jaxb.Target;

/** Runs jOOQ's JavaGenerator in the tests. */
final class JooqGeneration
{

    private JooqGeneration()
    {
    }

    /**
     * Generates schema {@code app} with {@code databaseClass} into {@code target}.
     *
     * @param properties the database's properties, as key and value pairs
     */
    static void generate(Path basedir, String databaseClass, Path target, String... properties) throws Exception
    {
        List<Property> databaseProperties = new ArrayList<>();
        for (int i = 0; i < properties.length; i += 2) {
            databaseProperties.add(new Property().withKey(properties[i]).withValue(properties[i + 1]));
        }
        GenerationTool.generate(new Configuration()
            .withBasedir(basedir.toString())
            .withLogging(Logging.WARN)
            .withGenerator(new Generator()
                .withName(JavaGenerator.class.getName())
                .withDatabase(new Database().withName(databaseClass).withInputSchema("app").withProperties(databaseProperties))
                .withGenerate(new Generate().withGeneratedAnnotation(false))
                .withTarget(new Target().withPackageName("com.example.jooq").withDirectory(target.toString()))));
    }

}
