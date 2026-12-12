package net.simforge.refdata.airports.service.chartfox;

import lombok.Value;

import java.util.List;

/**
 * One line of the list of charts of an airport.
 */
@Value
public class ChartDto {
    String id;
    String tab;
    String name;
    String code;
    List<String> runways;
}
