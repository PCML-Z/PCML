package com.pmcl.core.market;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PmclPluginStoreClientTest {

    private static final String SHA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

    @Test
    void alwaysSearchesRepositoriesTaggedAsPmclPlugins() {
        assertEquals("topic:pmcl-plugin", PmclPluginStoreClient.searchQuery(""));
        assertEquals("topic:pmcl-plugin", PmclPluginStoreClient.searchQuery("  "));
        assertEquals(
                "launcher topic:pmcl-plugin in:name,description,readme",
                PmclPluginStoreClient.searchQuery("launcher")
        );
    }

    @Test
    void parsesGithubRepositorySearchResults() throws Exception {
        String json = """
                {
                  "total_count": 1,
                  "items": [{
                    "full_name": "someone/pmcl-plugin",
                    "name": "PMCL Plugin",
                    "html_url": "https://github.com/someone/pmcl-plugin",
                    "description": "A plugin",
                    "updated_at": "2026-09-26T00:00:00Z",
                    "stargazers_count": 12,
                    "owner": {"login": "someone"}
                  }]
                }
                """;

        PmclPluginStoreClient.StorePage result = PmclPluginStoreClient.parseSearch(json);

        assertEquals(1, result.total);
        assertEquals(1, result.plugins.size());
        StorePlugin repository = result.plugins.get(0);
        assertEquals("someone/pmcl-plugin", repository.id);
        assertEquals("someone", repository.author);
        assertEquals(12, repository.stars);
        assertEquals("", repository.downloadUrl);
        assertEquals("https://github.com/someone/pmcl-plugin", repository.homepage);
    }

    @Test
    void choosesOnlyStableReleaseAssetsWithSha256AndMatchingRepositoryUrl() throws Exception {
        StorePlugin repository = repository();
        String json = """
                [
                  {"tag_name":"v3-beta","draft":false,"prerelease":true,"assets":[]},
                  {"tag_name":"v2","draft":false,"prerelease":false,"published_at":"2026-09-26",
                   "assets":[
                     {"name":"plugin.jar","url":"https://api.github.com/repos/someone/other/releases/assets/1",
                      "digest":"sha256:%s","size":99,"download_count":5},
                     {"name":"plugin.jar","url":"https://api.github.com/repos/someone/pmcl-plugin/releases/assets/2",
                      "digest":"sha256:%s","size":100,"download_count":7}
                   ]}
                ]
                """.formatted(SHA, SHA);

        StorePlugin release = PmclPluginStoreClient.parseReleases(repository, json);

        assertNotNull(release);
        assertEquals("v2", release.version);
        assertEquals("jar", release.packageType);
        assertEquals("https://api.github.com/repos/someone/pmcl-plugin/releases/assets/2", release.downloadUrl);
        assertEquals(SHA, release.sha256);
        assertEquals(7, release.downloads);
    }

    @Test
    void rejectsReleasesWithoutValidDigestOrInstallablePackage() throws Exception {
        String json = """
                [{"tag_name":"v1","draft":false,"prerelease":false,"assets":[
                  {"name":"plugin.jar","url":"https://api.github.com/repos/someone/pmcl-plugin/releases/assets/3",
                   "digest":null},
                  {"name":"source.zip","url":"https://api.github.com/repos/someone/pmcl-plugin/releases/assets/4",
                   "digest":"sha256:%s"}
                ]}]
                """.formatted(SHA);

        assertNull(PmclPluginStoreClient.parseReleases(repository(), json));
    }

    @Test
    void allowsOnlyGithubApiAssetForItsRepository() {
        assertNull(PmclPluginStoreClient.githubAssetError(
                "https://api.github.com/repos/someone/pmcl-plugin/releases/assets/42", "someone/pmcl-plugin"));
        assertNotNull(PmclPluginStoreClient.githubAssetError(
                "https://api.github.com/repos/someone/other/releases/assets/42", "someone/pmcl-plugin"));
        assertNotNull(PmclPluginStoreClient.githubAssetError(
                "https://evil.example/repos/someone/pmcl-plugin/releases/assets/42", "someone/pmcl-plugin"));
        assertTrue(PmclPluginStoreClient.githubApiError("http://api.github.com/repos/a/b").contains("https"));
    }

    private static StorePlugin repository() {
        return new StorePlugin(
                "someone/pmcl-plugin", "PMCL Plugin", "", "someone", "A plugin", "A plugin",
                0, 12, "2026-09-26", "", "https://github.com/someone/pmcl-plugin", "", "", "", 0
        );
    }
}
