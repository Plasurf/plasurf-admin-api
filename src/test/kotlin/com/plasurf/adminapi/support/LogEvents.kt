package com.plasurf.adminapi.support

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import org.slf4j.LoggerFactory
import java.util.concurrent.CopyOnWriteArrayList

/** [loggerName]으로 남긴 로그를 모은다. 로그에 붙은 값(MDC)까지 확인할 때 쓰고, 끝나면 [close]로 뗀다. */
class LogEvents(
    loggerName: String,
) : AutoCloseable {
    private val logger = LoggerFactory.getLogger(loggerName) as Logger
    private val collected = CopyOnWriteArrayList<ILoggingEvent>()
    private val appender =
        object : AppenderBase<ILoggingEvent>() {
            override fun append(event: ILoggingEvent) {
                // MDC는 처음 읽을 때 복사된다. 로그를 남긴 스레드에서 읽어 둔다.
                event.mdcPropertyMap
                collected += event
            }
        }

    init {
        appender.context = logger.loggerContext
        appender.start()
        logger.addAppender(appender)
    }

    val all: List<ILoggingEvent> get() = collected.toList()

    override fun close() {
        logger.detachAppender(appender)
        appender.stop()
    }
}
