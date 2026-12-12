package net.simforge.refdata.airports.service;

import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The charts for the panel. A stub so far: {@code /ping} tells that this build is the one that runs.
 */
@RestController
@RequestMapping("/chartfox/v1")
@CrossOrigin
public class ChartFoxController {

    @GetMapping("/ping")
    public String ping() {
        return "chartfox stub 2026-12-12 #2";
    }
}
