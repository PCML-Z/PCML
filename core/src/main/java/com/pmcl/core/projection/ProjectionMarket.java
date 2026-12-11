package com.pmcl.core.projection;

import com.pmcl.core.download.DownloadManager;
import okhttp3.OkHttpClient;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 投影市场。Reden 投影库和 MCS 蓝图站各查一页，全部页把两边拼在一起。
 */
public final class ProjectionMarket {

    public static final String ALL = "all";
    public static final String REDEN = "reden";
    public static final String MCS = "mcs";

    private final RedenLitematicaClient reden;
    private final McsBlueprintClient mcs;

    public ProjectionMarket(DownloadManager downloads) {
        OkHttpClient http = downloads.httpClient().newBuilder()
                .callTimeout(12, TimeUnit.SECONDS)
                .build();
        this.reden = new RedenLitematicaClient(http);
        this.mcs = new McsBlueprintClient(http);
    }

    public ProjectionSearchPage search(String source, String query, String gameVersion, String format,
                                       String sort, int page, int limit) throws IOException {
        String which = source == null || source.isBlank() ? ALL : source;
        boolean wantReden = (ALL.equals(which) || REDEN.equals(which)) && redenFormat(format);
        boolean wantMcs = ALL.equals(which) || MCS.equals(which);
        if (!wantReden && !wantMcs) return new ProjectionSearchPage(List.of(), 0, "");
        if (wantReden && !wantMcs) return reden.search(query, page, limit);
        if (!wantReden) return mcs.list(query, gameVersion, format, sort, page + 1, limit);
        int half = Math.max(1, limit / 2);
        CompletableFuture<ProjectionSearchPage> redenPage = CompletableFuture.supplyAsync(() -> {
            try {
                return reden.search(query, page, half);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
        CompletableFuture<ProjectionSearchPage> mcsPage = CompletableFuture.supplyAsync(() -> {
            try {
                return mcs.list(query, gameVersion, format, sort, page + 1, half);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
        ProjectionSearchPage left = null;
        ProjectionSearchPage right = null;
        String warning = "";
        try {
            left = redenPage.join();
        } catch (RuntimeException e) {
            warning = "Reden";
        }
        try {
            right = mcsPage.join();
        } catch (RuntimeException e) {
            warning = warning.isEmpty() ? "MCS" : warning + ", MCS";
        }
        if (left == null && right == null) {
            throw new IOException(warning);
        }
        List<ProjectionListing> items = new ArrayList<>();
        int total = 0;
        if (left != null) {
            items.addAll(left.getItems());
            total += left.getTotal();
        }
        if (right != null) {
            items.addAll(right.getItems());
            total += right.getTotal();
        }
        return new ProjectionSearchPage(items, total, warning);
    }

    private static boolean redenFormat(String format) {
        return format == null || format.isBlank() || "litematica".equals(format);
    }
}
