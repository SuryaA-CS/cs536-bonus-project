package edu.purdue.cs536.sgstream.protocol;

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.junit.Test;

public class TraceLogTest {
    @Test
    public void writesHeaderRowsAndQuotesFields() throws Exception {
        File dir = Files.createTempDirectory("trace").toFile();
        TraceLog log = TraceLog.create(new File(dir, "run-01"), "events.csv", "wall_us,event,detail");
        log.row(1, "glasses_connected", "10.0.0.2");
        log.row(2, "glasses_disconnected", "reset, by peer \"x\"");
        log.close();
        List<String> lines = Files.readAllLines(new File(dir, "run-01/events.csv").toPath(), StandardCharsets.UTF_8);
        assertEquals(List.of("wall_us,event,detail", "1,glasses_connected,10.0.0.2",
                "2,glasses_disconnected,\"reset, by peer \"\"x\"\"\""), lines);
    }
}
