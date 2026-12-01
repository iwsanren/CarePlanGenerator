package com.page24.backend.rules;

import java.util.List;

/** The four sections the prompts ask for, and the headings accepted for each (lower case, without markup). */
public enum RequiredSection {
    PROBLEM_LIST("problem list", "drug therapy problems", "dtps", "dtp"),
    GOALS("goals", "smart goals", "goal"),
    INTERVENTIONS("pharmacist interventions", "interventions"),
    MONITORING_PLAN("monitoring plan", "monitoring");

    private final List<String> names;

    RequiredSection(String... names) {
        this.names = List.of(names);
    }

    List<String> names() {
        return names;
    }
}
