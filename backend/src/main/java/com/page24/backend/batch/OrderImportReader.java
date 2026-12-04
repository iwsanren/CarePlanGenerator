package com.page24.backend.batch;

import com.page24.backend.entity.OrderImport;
import com.page24.backend.repository.OrderImportRepository;
import org.springframework.batch.infrastructure.item.ItemReader;

import java.util.Iterator;
import java.util.List;

/**
 * Hands out the rows of the stored file, from the first one on in every run; rows that already have a result are
 * skipped by the processor. A new instance per step execution (step scope).
 */
class OrderImportReader implements ItemReader<OrderImportItem> {

    private final Long importId;
    private final OrderImportRepository imports;
    private Iterator<OrderImportItem> items;

    OrderImportReader(Long importId, OrderImportRepository imports) {
        this.importId = importId;
        this.imports = imports;
    }

    @Override
    public OrderImportItem read() {
        if (items == null) {
            items = load().iterator();
        }
        return items.hasNext() ? items.next() : null;
    }

    private List<OrderImportItem> load() {
        try {
            OrderImport stored = imports.findById(importId).orElseThrow();
            byte[] content = stored.getFileContent();
            if (content == null) {
                throw new IllegalStateException("The file has been deleted");
            }
            // the number of rows was checked when the file was accepted; a lower limit since then does not apply
            return OrderImportCsv.read(content, Integer.MAX_VALUE).stream()
                    .map(row -> new OrderImportItem(importId, stored.getRunBySubject(), row))
                    .toList();
        } catch (RuntimeException e) {
            // line 0: the rows could not be read at all
            throw new OrderImportStoppedException(0, e.getClass().getSimpleName());
        }
    }
}
