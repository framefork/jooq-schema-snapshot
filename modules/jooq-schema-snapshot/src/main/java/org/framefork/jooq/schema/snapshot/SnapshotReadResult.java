package org.framefork.jooq.schema.snapshot;

import java.util.List;
import org.jooq.util.xml.jaxb.InformationSchema;

/**
 * What a {@link SnapshotReader} read.
 *
 * @param informationSchema the model, the one jOOQ's {@code XMLDatabase} generates code from
 * @param warnings what the reader left out the way jOOQ leaves it out of a live database, such as a foreign key into a table missing from the files
 */
public record SnapshotReadResult(InformationSchema informationSchema, List<String> warnings)
{

    public SnapshotReadResult
    {
        warnings = List.copyOf(warnings);
    }

}
