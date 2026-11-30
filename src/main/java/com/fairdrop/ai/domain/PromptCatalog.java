package com.fairdrop.ai.domain;

import java.util.Collection;

public interface PromptCatalog {
    PromptTemplate get(String id);

    Collection<PromptTemplate> active();
}
