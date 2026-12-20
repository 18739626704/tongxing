package app.tongxing;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@SpringBootApplication
@EnableScheduling
public class Tongxing {
    public static void main(String[] args) {
        SpringApplication.run(Tongxing.class, args);
    }
}

@Controller
class WebHome {
    @GetMapping({"/", "/app", "/app/"})
    String home() { return "forward:/app/index.html"; }
}
