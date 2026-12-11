package com.pmcl.core.projection;

import java.util.List;

/** 一页投影搜索结果。warning 是某个来源失败时仍能展示另一来源的说明。 */
public final class ProjectionSearchPage {
    private final List<ProjectionListing> items;
    private final int total;
    private final String warning;

    public ProjectionSearchPage(List<ProjectionListing> items, int total, String warning) {
        this.items = items == null ? List.of() : List.copyOf(items);
        this.total = total;
        this.warning = warning == null ? "" : warning;
    }

    public List<ProjectionListing> getItems() { return items; }
    public int getTotal() { return total; }
    public String getWarning() { return warning; }
}
