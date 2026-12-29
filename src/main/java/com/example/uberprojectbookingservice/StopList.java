package com.example.uberprojectbookingservice;

import com.example.contracts.TripStop;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

/** Keeps the stops of a trip as JSON in one column. They are always read and written together. */
@Converter
class StopList implements AttributeConverter<List<TripStop>, String> {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Override
    public String convertToDatabaseColumn(List<TripStop> stops) {
        return stops == null || stops.isEmpty() ? null : JSON.writeValueAsString(stops);
    }

    @Override
    public List<TripStop> convertToEntityAttribute(String json) {
        return json == null ? List.of() : List.of(JSON.readValue(json, TripStop[].class));
    }
}
