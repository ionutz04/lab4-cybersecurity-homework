package eu.iground;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

@Controller 
public class backendService2Controller {
    @RequestMapping("/service2")
    public String service2(){
        return "service2.html";
    }
}
