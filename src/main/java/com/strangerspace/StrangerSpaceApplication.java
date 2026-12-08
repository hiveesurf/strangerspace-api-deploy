package com.strangerspace;

import com.strangerspace.admin.AdminCli;
import com.strangerspace.config.AppProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(AppProperties.class)
public class StrangerSpaceApplication {

    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("admin")) {
            System.exit(AdminCli.main(args, System.getenv()));
        }
        SpringApplication.run(StrangerSpaceApplication.class, args);
    }
}
