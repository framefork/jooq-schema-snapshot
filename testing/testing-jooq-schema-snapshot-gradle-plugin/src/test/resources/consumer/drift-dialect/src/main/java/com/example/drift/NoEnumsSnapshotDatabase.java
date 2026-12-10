package com.example.drift;

import java.util.List;
import org.framefork.jooq.schema.snapshot.mysql.MySqlSnapshotDatabase;
import org.jooq.meta.EnumDefinition;

public class NoEnumsSnapshotDatabase extends MySqlSnapshotDatabase {

    @Override
    protected List<EnumDefinition> getEnums0() { return List.of(); }
}
