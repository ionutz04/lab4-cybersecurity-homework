package eu.iground;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

@Controller 
public class backendService1Controller {
    @RequestMapping("/service1")
    public String service1(){
        return "service1.html";
    }
}
