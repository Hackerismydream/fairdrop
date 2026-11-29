package com.fairdrop.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * 测试库每次启动先执行 test-drop-tables.sql 再执行 schema.sql。schema.sql 加了表、test-drop-tables.sql 忘了加，
 * 测试库里那张表就一直是第一次建出来的样子，之后改的列和索引都不会生效。这里检查两份文件对得上：
 * 删的表和建的表是同一批，删的顺序是建的顺序倒过来（后建的表可能引用先建的表，先删）。
 */
class TestDropTablesTest {

    private static final Pattern CREATE = Pattern.compile(
            "(?im)^\\s*CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?`?(\\w+)`?");
    private static final Pattern DROP = Pattern.compile(
            "(?im)^\\s*DROP\\s+TABLE\\s+(?:IF\\s+EXISTS\\s+)?`?(\\w+)`?");

    @Test
    void dropsEveryTableOfTheSchema_inReverseCreationOrder() throws IOException {
        List<String> created = tables(CREATE, read("/db/schema.sql"));
        List<String> dropped = tables(DROP, read("/db/test-drop-tables.sql"));

        assertThat(created).as("schema.sql 里没找到 CREATE TABLE").isNotEmpty();
        assertThat(dropped).as("test-drop-tables.sql 要删掉 schema.sql 建的每一张表，不多不少")
                .containsExactlyInAnyOrderElementsOf(created);
        List<String> reversed = new ArrayList<>(created);
        Collections.reverse(reversed);
        assertThat(dropped).as("删表顺序要和建表顺序相反").containsExactlyElementsOf(reversed);
    }

    private static List<String> tables(Pattern pattern, String sql) {
        List<String> names = new ArrayList<>();
        Matcher m = pattern.matcher(stripComments(sql));
        while (m.find()) {
            names.add(m.group(1).toLowerCase());
        }
        return names;
    }

    /** 去掉 -- 开头的整行注释：注释里写到 CREATE TABLE 不算。 */
    private static String stripComments(String sql) {
        return sql.lines().filter(l -> !l.stripLeading().startsWith("--"))
                .reduce(new StringBuilder(), (b, l) -> b.append(l).append('\n'), StringBuilder::append).toString();
    }

    private static String read(String resource) throws IOException {
        try (InputStream in = TestDropTablesTest.class.getResourceAsStream(resource)) {
            assertThat(in).as("找不到 %s", resource).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
