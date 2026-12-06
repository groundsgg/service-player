package gg.grounds.rest

import io.micrometer.core.instrument.MeterRegistry
import io.quarkus.runtime.Startup
import jakarta.enterprise.context.ApplicationScoped
import jakarta.ws.rs.NameBinding
import jakarta.ws.rs.Priorities
import jakarta.ws.rs.core.HttpHeaders
import jakarta.ws.rs.core.Response
import java.util.concurrent.Semaphore
import org.eclipse.microprofile.config.inject.ConfigProperty
import org.jboss.resteasy.reactive.server.ServerRequestFilter
import org.jboss.resteasy.reactive.server.spi.ResteasyReactiveContainerRequestContext

@NameBinding
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
annotation class SessionRead

@Startup
@ApplicationScoped
class SessionReadAdmission(
    @ConfigProperty(name = "grounds.player.session-reads.capacity") capacity: Int,
    meters: MeterRegistry,
) {
    private val permits: Semaphore

    init {
        require(capacity > 0) { "grounds.player.session-reads.capacity must be positive" }
        permits = Semaphore(capacity)
        meters.gauge("player.sessions.read.admitted", permits) {
            capacity - it.availablePermits().toDouble()
        }
    }

    /**
     * Count the synchronous REST chain from before dispatch until its worker finishes, including
     * request-body and auth failures. A socket disconnect alone cannot release a worker's place.
     */
    @SessionRead
    @ServerRequestFilter(nonBlocking = true, priority = Priorities.AUTHENTICATION - 1)
    fun admit(request: ResteasyReactiveContainerRequestContext): Response? {
        if (!permits.tryAcquire()) {
            return Response.status(503)
                .type(ProblemDetails.PROBLEM_JSON)
                .header(HttpHeaders.RETRY_AFTER, "1")
                .entity(
                    ProblemDetails(
                        "Service unavailable",
                        503,
                        "Session reads are busy.",
                        "store_unavailable",
                    )
                )
                .build()
        }
        request.serverRequestContext.registerCompletionCallback { permits.release() }
        return null
    }
}
