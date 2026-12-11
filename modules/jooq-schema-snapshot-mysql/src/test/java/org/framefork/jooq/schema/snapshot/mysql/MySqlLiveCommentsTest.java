package org.framefork.jooq.schema.snapshot.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MySqlLiveCommentsTest
{

    @Test
    void aTrimmedCommentGetsItsSpacesBack()
    {
        assertThat(MySqlLiveComments.restored("x", "x ")).isEqualTo("x ");
        assertThat(MySqlLiveComments.restored("y", " y")).isEqualTo(" y");
        assertThat(MySqlLiveComments.restored("z", " z\t")).isEqualTo(" z\t");
        assertThat(MySqlLiveComments.restored("", " ")).isEqualTo(" ");
        assertThat(MySqlLiveComments.restored(null, " ")).isEqualTo(" ");
    }

    @Test
    void aCommentGetsItsTabsAndLineBreaksBack()
    {
        assertThat(MySqlLiveComments.restored("a b", "a\tb")).isEqualTo("a\tb");
        assertThat(MySqlLiveComments.restored("a    b", "a\tb")).isEqualTo("a\tb");
        assertThat(MySqlLiveComments.restored("a\nb", "a\r\nb\r")).isEqualTo("a\r\nb\r");
        assertThat(MySqlLiveComments.restored("ab", "a\tb")).isNull();
        assertThat(MySqlLiveComments.restored("a\tc", "a\tb")).isNull();
    }

    @Test
    void anyOtherCommentIsLeftAsJooqExportedIt()
    {
        assertThat(MySqlLiveComments.restored("x", "x")).isNull();
        assertThat(MySqlLiveComments.restored("other", "x ")).isNull();
        assertThat(MySqlLiveComments.restored("", "VIEW")).isNull();
        assertThat(MySqlLiveComments.restored("x", null)).isNull();
    }
}
