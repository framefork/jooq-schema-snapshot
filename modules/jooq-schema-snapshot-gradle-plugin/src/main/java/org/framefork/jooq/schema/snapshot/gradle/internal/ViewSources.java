package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.util.Objects;
import java.util.regex.Pattern;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.Table;
import org.jooq.util.xml.jaxb.TableType;

/** The SQL of the views in a model, which a snapshot of view signatures does not hold. */
final class ViewSources
{

    /** A view whose last element is its name, which the definition would follow. */
    private static final Pattern NO_DEFINITION = Pattern.compile("(</table_name>)(\\s*</view>)");

    private ViewSources()
    {
    }

    /** Whether the model has a view or materialized view without a definition. */
    static boolean missing(InformationSchema model)
    {
        return model.getTables().stream()
            .filter(table -> table.getTableType() == TableType.VIEW || table.getTableType() == TableType.MATERIALIZED_VIEW)
            .anyMatch(table -> !hasDefinition(model, table));
    }

    /** Removes the definition of every view from the model. The view stays, as a table of the type view, with its columns. */
    static void remove(InformationSchema model)
    {
        model.getViews().clear();
    }

    /**
     * The XML of a model with a blank definition in each view that has none, which is the same to {@link #missing}. jOOQ's XMLGenerator writes such a
     * view, and reading its XML back logs an error, because jOOQ's XML schema requires a definition.
     */
    static String withBlankDefinitions(String xml)
    {
        return NO_DEFINITION.matcher(xml).replaceAll("$1<view_definition></view_definition>$2");
    }

    private static boolean hasDefinition(InformationSchema model, Table table)
    {
        return model.getViews().stream().anyMatch(view -> Objects.equals(view.getTableSchema(), table.getTableSchema())
            && Objects.equals(view.getTableName(), table.getTableName())
            && view.getViewDefinition() != null && !view.getViewDefinition().isBlank());
    }

}
