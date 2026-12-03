package com.example.demo.domain;

import java.time.LocalDateTime;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class AuditLog {

    /**
     * IDENTITY (not the default AUTO/SEQUENCE) on purpose: with a sequence, Hibernate issues
     * "select next value for ..." statements that the counter would classify as SELECTs, and
     * defers the INSERT until flush. IDENTITY keeps counts deterministic: INSERT runs at persist().
     */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String action;

    private LocalDateTime createdAt;
}
