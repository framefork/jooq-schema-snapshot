package org.framefork.jooq.schema.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SnapshotFileTest
{

    @Test
    void readsUtf8WithoutAByteOrderMarkAndFailsOnAnythingElse(@TempDir Path dir) throws IOException
    {
        Path file = dir.resolve("schema.sql");
        Files.writeString(file, "\uFEFFžluť\n");
        assertThat(SnapshotFile.read(file)).isEqualTo("žluť\n");

        Files.write(file, new byte[] {'a', (byte) 0xFF});
        assertThatThrownBy(() -> SnapshotFile.read(file)).isInstanceOf(SnapshotException.class).hasMessageStartingWith("schema.sql is not valid UTF-8. ");
    }

}
