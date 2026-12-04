package com.page24.backend.repository;

import com.page24.backend.entity.OrderImportRow;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface OrderImportRowRepository extends JpaRepository<OrderImportRow, Long> {

    boolean existsByImportIdAndLineNumber(Long importId, int lineNumber);

    List<OrderImportRow> findByImportIdOrderByLineNumber(Long importId);
}
