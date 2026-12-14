package dev.changetreestats;

import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.util.diff.FilesTooBigForDiffException;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class LineStatsTest {
    static Stream<Arguments> revisions() {
        String repeated = "a repeated line\n".repeat(5000);
        String longLine = "x".repeat(70_000);
        return Stream.of(
                arguments("пустой файл", "", "", 0, 0),
                arguments("пустая строка", "", "\n", 1, 0),
                arguments("удаление без завершающего переноса", "one\ntwo", "", 0, 2),
                arguments("замена и добавление", "a\nb\nc\n", "a\nx\ny\nc\n", 2, 1),
                arguments("смена сторон", "a\nx\ny\nc\n", "a\nb\nc\n", 1, 2),
                arguments("добавление переноса в конце", "a", "a\n", 1, 1),
                arguments("разные окончания строк", "a\r\nb\r\n", "a\nb\n", 0, 0),
                arguments("одиночный возврат каретки", "я\rб", "я\nв", 1, 1),
                arguments("несколько пустых строк", "\n\nтекст\n\n", "\nтекст\n\n", 0, 1),
                arguments("добавление пустой строки в конце", "a\n", "a\n\n", 1, 0),
                arguments("вставка между повторами", repeated + repeated, repeated + "new\n" + repeated, 1, 0),
                arguments("удаление между повторами", repeated + "old\n" + repeated, repeated + repeated, 0, 1),
                arguments("неполное совпадение начала строки", "xy\n" + repeated, "x\n" + repeated, 1, 1),
                arguments("неполное совпадение конца строки", "xy\n" + repeated, "y\n" + repeated, 1, 1),
                arguments("одна длинная строка", longLine + "a" + longLine, longLine + "b" + longLine, 1, 1),
                arguments("перенос после длинной строки", repeated + longLine, repeated + longLine + "\n", 1, 1),
                arguments("пустая строка перед суффиксом", repeated, "\n" + repeated, 1, 0),
                arguments("удаление в конце", repeated + "last", repeated, 0, 1),
                arguments("замена с нормализацией", repeated.replace("\n", "\r\n") + "a", repeated + "b", 1, 1));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("revisions")
    void comparesRevisions(String scenario, String before, String after, int added, int deleted)
            throws FilesTooBigForDiffException {
        var progress = new EmptyProgressIndicator(ModalityState.nonModal());
        LineStats actual = LineStats.compare(before, after, progress);
        LineStats expected = new LineStats(added, deleted);
        assertEquals(expected, actual);
    }
}
