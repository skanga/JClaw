package com.jclaw.util;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import org.junit.jupiter.api.Test;
import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class ProductionLoggingPatternTest {
    @Test void productionPatternsCompileAndRedactMessagesAndExceptions() throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var document = factory.newDocumentBuilder().parse(Path.of("src/main/resources/logback.xml").toFile());
        var patterns = document.getElementsByTagName("pattern");
        assertEquals(2,patterns.getLength());
        var context = new LoggerContext();
        try {
            context.setMDCAdapter(new LogbackMDCAdapter());
            for (int i=0;i<patterns.getLength();i++) {
                var layout = new PatternLayout();
                layout.setContext(context);
                layout.setPattern(patterns.item(i).getTextContent().trim());
                assertDoesNotThrow(layout::start);
                var event = new LoggingEvent("test",context.getLogger("test"),Level.ERROR,
                    "token=message-secret password: 'quoted-secret'",new IllegalStateException("credential=exception-secret"),null);
                String rendered = layout.doLayout(event);
                assertFalse(rendered.contains("message-secret"),rendered);
                assertFalse(rendered.contains("quoted-secret"),rendered);
                assertFalse(rendered.contains("exception-secret"),rendered);
                assertTrue(rendered.contains("token=***"),rendered);
                layout.stop();
            }
        } finally { context.stop(); }
    }
}
