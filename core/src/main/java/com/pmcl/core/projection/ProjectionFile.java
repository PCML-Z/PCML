package com.pmcl.core.projection;

/** 一个可下载的投影文件。 */
public final class ProjectionFile {
    private final String name;
    private final String url;
    private final long size;

    public ProjectionFile(String name, String url, long size) {
        this.name = name == null ? "" : name;
        this.url = url == null ? "" : url;
        this.size = size;
    }

    public String getName() { return name; }
    public String getUrl() { return url; }
    public long getSize() { return size; }
}
