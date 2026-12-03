package io.dfox.commerce.http

import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.DockerImageName
import org.testcontainers.utility.MountableFile
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlin.io.path.Path

/**
 * One Keycloak, in a container, running the realm that `compose.yaml` runs, from the same file and
 * with the same theme, and started the first time a test asks for it. Testcontainers removes it
 * when the run ends.
 */
object KeycloakTestServer {
    private const val PORT = 8080

    private val keycloak = GenericContainer(DockerImageName.parse("quay.io/keycloak/keycloak:26.8.2"))
        .withExposedPorts(PORT)
        .withCommand("start-dev", "--import-realm")
        .withCopyFileToContainer(
            MountableFile.forHostPath(Path(System.getProperty("commerce.rootDir"), "keycloak", "commerce-realm.json")),
            "/opt/keycloak/data/import/commerce-realm.json"
        )
        // The theme the realm names, so the tests fill in the same pages people see
        .withCopyFileToContainer(
            MountableFile.forHostPath(Path(System.getProperty("commerce.rootDir"), "keycloak", "themes", "commerce")),
            "/opt/keycloak/themes/commerce"
        )
        // The realm is there once it's imported, which is after Keycloak first answers
        .waitingFor(Wait.forHttp("/realms/commerce").forPort(PORT).forStatusCode(200).withStartupTimeout(Duration.ofMinutes(3)))
        .apply { start() }

    /** The realm's address, which is also the issuer its tokens name */
    val realmUrl: String
        get() = "http://${keycloak.host}:${keycloak.getMappedPort(PORT)}/realms/commerce"

    /**
     * Fills in Keycloak's sign-in form, as a person in a browser would, starting from [signInUrl],
     * where the shop sent the browser.
     *
     * @param signInUrl the realm's sign-in address
     * @param username who signs in
     * @param password their password
     * @return where Keycloak sends the browser back to, which is the shop's callback, with a code
     */
    fun signIn(signInUrl: String, username: String, password: String): URI {
        val browser = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
        val form = browser.send(HttpRequest.newBuilder(URI(signInUrl)).build(), HttpResponse.BodyHandlers.ofString())
        val page = form.body()
        // Keycloak's cookies tie the form to its answer. They're sent back by hand, since the JDK's
        // cookie store won't keep cookies for localhost.
        val cookies = form.headers().allValues("Set-Cookie").joinToString("; ") { it.substringBefore(';') }
        val action = checkNotNull(Regex("""action="([^"]+)"""").find(page)) { "Keycloak's page has no sign-in form: $page" }
            .groupValues[1].replace("&amp;", "&")
        val fields = mapOf("username" to username, "password" to password, "credentialId" to "")
            .entries.joinToString("&") { (name, value) -> "$name=${URLEncoder.encode(value, Charsets.UTF_8)}" }
        val answer = browser.send(
            HttpRequest.newBuilder(URI(action))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Cookie", cookies)
                .POST(HttpRequest.BodyPublishers.ofString(fields))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        )
        val location = answer.headers().firstValue("Location").orElseThrow { IllegalStateException("Keycloak didn't sign $username in: ${answer.body()}") }
        return URI(location)
    }
}
