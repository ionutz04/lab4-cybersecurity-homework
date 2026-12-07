package eu.iground.lab4_cs;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(ProxyProperties.class)
public class Lab4CsApplication {

	public static void main(String[] args) {
		SpringApplication.run(Lab4CsApplication.class, args);
	}

}
