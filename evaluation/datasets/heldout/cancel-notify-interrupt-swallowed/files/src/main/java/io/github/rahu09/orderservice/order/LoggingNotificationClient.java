package io.github.rahu09.orderservice.order;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Stand-in until the notification provider is integrated: logs that a message would be sent. */
@Component
public class LoggingNotificationClient implements NotificationClient {

	private static final Logger log = LoggerFactory.getLogger(LoggingNotificationClient.class);

	@Override
	public void send(String customerId, String message) {
		log.info("Notification sent ({} characters)", message.length());
	}
}
