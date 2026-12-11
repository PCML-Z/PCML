package com.pmcl.core.projection;

import java.util.Collections;
import java.util.List;

/** 投影市场里的一条作品。 */
public final class ProjectionListing {
    private final String source;
    private final String id;
    private final String title;
    private final String summary;
    private final String author;
    private final String coverUrl;
    private final String pageUrl;
    private final String gameVersion;
    private final String format;
    private final long downloads;
    private final long updatedAt;
    private final List<ProjectionFile> files;

    public ProjectionListing(String source, String id, String title, String summary, String author,
                             String coverUrl, String pageUrl, String gameVersion, String format,
                             long downloads, long updatedAt, List<ProjectionFile> files) {
        this.source = source == null ? "" : source;
        this.id = id == null ? "" : id;
        this.title = title == null ? "" : title;
        this.summary = summary == null ? "" : summary;
        this.author = author == null ? "" : author;
        this.coverUrl = coverUrl == null ? "" : coverUrl;
        this.pageUrl = pageUrl == null ? "" : pageUrl;
        this.gameVersion = gameVersion == null ? "" : gameVersion;
        this.format = format == null ? "" : format;
        this.downloads = downloads;
        this.updatedAt = updatedAt;
        this.files = files == null ? List.of() : List.copyOf(files);
    }

    public String getSource() { return source; }
    public String getId() { return id; }
    public String getTitle() { return title; }
    public String getSummary() { return summary; }
    public String getAuthor() { return author; }
    public String getCoverUrl() { return coverUrl; }
    public String getPageUrl() { return pageUrl; }
    public String getGameVersion() { return gameVersion; }
    public String getFormat() { return format; }
    public long getDownloads() { return downloads; }
    public long getUpdatedAt() { return updatedAt; }
    public List<ProjectionFile> getFiles() { return Collections.unmodifiableList(files); }
}
