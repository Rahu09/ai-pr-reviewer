package io.github.rahu09.prreviewer.queue;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Switches the polling worker on. Off in tests, which drive a worker themselves. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "reviewer.queue.worker-enabled", matchIfMissing = true)
@EnableScheduling
@Import(ReviewWorker.class)
class QueueConfiguration {
}
