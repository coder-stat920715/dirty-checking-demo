package com.example.demo.exception;

/** A checked exception: Spring's default @Transactional does NOT roll back on it. */
public class BusinessCheckedException extends Exception {
    public BusinessCheckedException(String message) {
        super(message);
    }
}
