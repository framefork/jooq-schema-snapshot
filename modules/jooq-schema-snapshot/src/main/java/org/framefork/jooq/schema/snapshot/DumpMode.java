package org.framefork.jooq.schema.snapshot;

import java.util.Locale;

/**
 * How much of the code in the database a dump holds. {@link DumpOptions#routines()} sets it for functions and procedures, {@link DumpOptions#views()}
 * for views and materialized views.
 *
 * <p>Code is what the author wrote between the object's signature and its end: a routine's body, a view's select. The signature is what jOOQ generates
 * from: a routine's name, parameters and return type, a view's name and columns.
 */
public enum DumpMode
{

    /**
     * The snapshot leaves the objects out. The drift check cannot tell when a dumper ignores this mode for routines, because it then has jOOQ read none
     * on either side. So a dialect's own tests have to cover it.
     */
    NONE("none"),
    /**
     * The snapshot holds the signature with a placeholder for the code. A dumper has to meet three conditions:
     *
     * <ul>
     *   <li>The statement loads into a server of the dialect, without the objects the code uses.</li>
     *   <li>A routine's placeholder body fails when the routine is called, so nobody takes a database loaded from the snapshot for a working one. A
     *       view's placeholder select returns no rows.</li>
     *   <li>A change of the code alone does not change the statement.</li>
     * </ul>
     *
     * <p>jOOQ does not read a routine's body, so routines generate the same Java as with {@link #FULL}. It puts a view's select into the generated
     * class, so the reader has to leave a placeholder select out of its model: no view element for the view, or one with no definition. The drift
     * check then compares the views without their selects.
     */
    SIGNATURES("signatures"),
    /** The snapshot holds the signature and the code, normalized so that it depends only on the schema. */
    FULL("full"),
    ;

    private final String id;

    DumpMode(String id)
    {
        this.id = id;
    }

    /** The mode's name in build scripts: {@code none}, {@code signatures} or {@code full}. */
    public String id()
    {
        return id;
    }

    /**
     * The mode of an {@link #id()}, ignoring case.
     *
     * @throws IllegalArgumentException for an unknown id
     */
    public static DumpMode fromId(String id)
    {
        for (DumpMode mode : values()) {
            if (mode.id.equals(id.toLowerCase(Locale.ROOT))) {
                return mode;
            }
        }
        throw new IllegalArgumentException("Unknown dump mode '" + id + "'; use none, signatures or full");
    }

}
