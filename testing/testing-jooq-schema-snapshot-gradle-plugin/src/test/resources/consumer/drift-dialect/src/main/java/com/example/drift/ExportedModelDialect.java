package com.example.drift;

import java.sql.Connection;
import java.sql.SQLException;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.InformationSchema;

/** The reader of {@link ModelDriftDialect}, whose model is not compared: the snapshot Database, MySQL's own, is exported instead. */
public class ExportedModelDialect extends ModelDriftDialect {

    public String id() { return "mysql-exported-model"; }
    public boolean comparesExportedModels() { return true; }

    /** MySQL's, without the user type of an enum column, which the export of the snapshot Database loses. */
    public void completeLiveModel(InformationSchema liveModel, Connection connection) throws SQLException {
        super.completeLiveModel(liveModel, connection);
        for (Column column : liveModel.getColumns()) {
            column.setUdtSchema(null);
            column.setUdtName(null);
        }
    }
}
