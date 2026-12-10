package org.framefork.jooq.schema.snapshot.check;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SourceTreeDiffTest
{

    @TempDir
    Path tempDir;

    @Test
    void equalTreesDoNotDiffer() throws Exception
    {
        write("left/com/example/Orders.java", "class Orders {}");
        write("right/com/example/Orders.java", "class Orders {}");

        assertThat(SourceTreeDiff.compare(tempDir.resolve("left"), tempDir.resolve("right"))).isEmpty();
    }

    @Test
    void namesTheFilesThatDifferOrExistOnOneSideOnly() throws Exception
    {
        write("left/com/example/Same.java", "class Same {}");
        write("right/com/example/Same.java", "class Same {}");
        write("left/com/example/Orders.java", "class Orders { String status; }");
        write("right/com/example/Orders.java", "class Orders { OrderStatus status; }");
        write("right/com/example/enums/OrderStatus.java", "enum OrderStatus {}");
        write("left/com/example/Legacy.java", "class Legacy {}");

        assertThat(SourceTreeDiff.compare(tempDir.resolve("left"), tempDir.resolve("right")))
            .containsExactly("com/example/Legacy.java", "com/example/Orders.java", "com/example/enums/OrderStatus.java");
    }

    @Test
    void aMissingTreeCountsAsEmpty() throws Exception
    {
        write("left/com/example/Orders.java", "class Orders {}");

        assertThat(SourceTreeDiff.compare(tempDir.resolve("left"), tempDir.resolve("missing"))).containsExactly("com/example/Orders.java");
        assertThat(SourceTreeDiff.compare(tempDir.resolve("missing"), tempDir.resolve("also-missing"))).isEmpty();
    }

    private void write(String path, String content) throws Exception
    {
        Path file = tempDir.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

}
