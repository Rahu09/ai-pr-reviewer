package io.github.rahu09.prreviewer.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.http.client.autoconfigure.HttpClientAutoConfiguration;
import org.springframework.boot.http.client.autoconfigure.imperative.ImperativeHttpClientAutoConfiguration;
import org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.client.RestClient;

/** The timeouts in application.yml must really reach the GitHub client: the queue's lease is computed from them. */
class GitHubTimeoutTest {

	@Test
	@Timeout(30)
	void aGitHubThatNeverAnswersIsGivenUpAtTheConfiguredTimeoutAndNamedInTheError() throws Exception {
		try (var silent = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) { // accepts, never answers
			new ApplicationContextRunner()
					.withInitializer(new ConfigDataApplicationContextInitializer())
					.withConfiguration(AutoConfigurations.of(HttpClientAutoConfiguration.class, ImperativeHttpClientAutoConfiguration.class,
							RestClientAutoConfiguration.class))
					.run(context -> {
						assertThat(context.getEnvironment().getProperty("spring.http.clients.read-timeout")).isEqualTo("10s");
						var properties = new GitHubProperties("http://127.0.0.1:" + silent.getLocalPort(), "fake", 1000);
						var client = new GitHubClient(context.getBean(RestClient.Builder.class), properties, () -> "fake");
						long started = System.nanoTime();

						assertThatThrownBy(() -> client.getPullRequest("o", "r", 1))
								.isInstanceOfSatisfying(GitHubException.class, e -> assertThat(e.kind()).isEqualTo(GitHubException.Kind.NO_RESPONSE))
								.hasMessageContaining("imeout");

						assertThat(Duration.ofNanos(System.nanoTime() - started)).isBetween(Duration.ofSeconds(9), Duration.ofSeconds(15));
					});
		}
	}
}
