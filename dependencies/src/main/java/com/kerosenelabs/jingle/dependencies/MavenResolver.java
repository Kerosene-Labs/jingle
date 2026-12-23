package com.kerosenelabs.jingle.dependencies;

import org.eclipse.aether.RepositoryException;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.collection.CollectRequest;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.repository.RepositoryPolicy;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.DependencyRequest;
import org.eclipse.aether.supplier.RepositorySystemSupplier;
import org.eclipse.aether.supplier.SessionBuilderSupplier;
import org.eclipse.aether.util.filter.DependencyFilterUtils;
import org.eclipse.aether.util.repository.SimpleArtifactDescriptorPolicy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Network boundary for resolving Maven artifacts from Maven Central via Eclipse Aether.
 *
 * <p>Enforces strict checksum verification, disables snapshots and repository overrides declared
 * inside POM descriptors, and passes only minimal host properties ({@code java.version},
 * {@code os.name}, {@code os.arch}, {@code os.version}) for profile activation. Locked restores
 * skip POM collection and version selection entirely.</p>
 */
final class MavenResolver {
    private static final RemoteRepository CENTRAL = new RemoteRepository.Builder(
            "central", "default", "https://repo.maven.apache.org/maven2/")
            .setSnapshotPolicy(new RepositoryPolicy(false, "never", "fail")).build();

    /**
     * Resolves Maven artifacts from Maven Central into {@code cache}.
     *
     * @param cache       local Maven repository directory
     * @param coordinates artifact coordinates to resolve
     * @param locked      when {@code true}, resolves exact pinned coordinates without POM traversal
     * @return resolved artifacts with local file paths
     * @throws IOException if resolution or checksum verification fails
     */
    static List<Artifact> resolve(Path cache, List<String> coordinates, boolean locked) throws IOException {
        if (coordinates.isEmpty()) return List.of();
        try (var system = new RepositorySystemSupplier().get();
             var session = new SessionBuilderSupplier(system).get()
                     .withLocalRepositoryBaseDirectories(cache)
                     // Maven profiles need these values. Keep unrelated host properties out of POM interpolation.
                     .setSystemProperties(Map.of("java.version", System.getProperty("java.version"),
                             "os.name", System.getProperty("os.name"), "os.arch", System.getProperty("os.arch"),
                             "os.version", System.getProperty("os.version")))
                     .setConfigProperty("aether.remoteRepositoryFilter.prefixes", false)
                     .setIgnoreArtifactDescriptorRepositories(true)
                     .setArtifactDescriptorPolicy(new SimpleArtifactDescriptorPolicy(false, false))
                     .setChecksumPolicy(RepositoryPolicy.CHECKSUM_POLICY_FAIL)
                     .build()) {
            if (locked) {
                var artifacts = new ArrayList<Artifact>();
                for (String coordinate : coordinates) {
                    var request = new ArtifactRequest(new DefaultArtifact(coordinate), List.of(CENTRAL), null);
                    artifacts.add(system.resolveArtifact(session, request).getArtifact());
                }
                return artifacts;
            }
            var collect = new CollectRequest().addRepository(CENTRAL);
            for (String coordinate : coordinates) {
                collect.addDependency(new Dependency(new DefaultArtifact(coordinate), "compile"));
            }
            var request = new DependencyRequest(collect, DependencyFilterUtils.classpathFilter("runtime"));
            return system.resolveDependencies(session, request).getArtifactResults().stream()
                    .map(result -> result.getArtifact()).toList();
        } catch (RepositoryException | IllegalArgumentException e) {
            throw new IOException("Cannot resolve " + String.join(", ", coordinates)
                    + " from Maven Central. Check the coordinates and network connection.", e);
        }
    }
}
