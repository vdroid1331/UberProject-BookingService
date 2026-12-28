package com.example.uberprojectbookingservice;

import com.example.contracts.AssignDriverRequest;
import com.example.contracts.BookingView;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/booking")
public class BookingController {

    private final BookingService bookingService;

    public BookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BookingView create(@Valid @RequestBody CreateBookingRequest request) {
        return bookingService.create(request);
    }

    @GetMapping("/{id}")
    public BookingView get(@PathVariable Long id) {
        return bookingService.get(id);
    }

    @PutMapping("/{id}/driver")
    public BookingView assignDriver(@PathVariable Long id, @Valid @RequestBody AssignDriverRequest request) {
        return bookingService.assignDriver(id, request.driverId());
    }
}
