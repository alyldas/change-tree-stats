package dev.changetreestats;

import com.intellij.util.diff.FilesTooBigForDiffException;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class LineStatsTest {
    static Stream<Arguments> revisions() {
        return Stream.of(
                arguments("пустой файл", "", "", 0, 0),
                arguments("пустая строка", "", "\n", 1, 0),
                arguments("удаление без завершающего переноса", "one\ntwo", "", 0, 2),
                arguments("замена и добавление", "a\nb\nc\n", "a\nx\ny\nc\n", 2, 1),
                arguments("смена сторон", "a\nx\ny\nc\n", "a\nb\nc\n", 1, 2),
                arguments("добавление переноса в конце", "a", "a\n", 1, 1),
                arguments("разные окончания строк", "a\r\nb\r\n", "a\nb\n", 0, 0),
                arguments("добавление пустой строки в конце", "a\n", "a\n\n", 1, 0));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("revisions")
    void comparesRevisions(String scenario, String before, String after, int added, int deleted)
            throws FilesTooBigForDiffException {
        LineStats actual = LineStats.compare(before, after);
        LineStats expected = new LineStats(added, deleted);
        assertEquals(expected, actual);
    }
}
