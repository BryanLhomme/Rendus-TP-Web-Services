package fr.ynov.shop.catalog;

import io.grpc.ForwardingServerCall;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.grpc.server.GlobalServerInterceptor;
import org.springframework.stereotype.Component;

// L'intercepteur passe sur chaque requete avant le service.
// Comme ca on a nos logs sans toucher au code de CatalogGrpcService.
@Component
@GlobalServerInterceptor
public class LoggingServerInterceptor implements ServerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(LoggingServerInterceptor.class);

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
                                                                 ServerCallHandler<ReqT, RespT> next) {
        long startTime = System.currentTimeMillis();
        String methodName = call.getMethodDescriptor().getFullMethodName();

        // On emballe l'appel pour savoir quand la reponse est finie (close)
        ServerCall<ReqT, RespT> loggingCall = new ForwardingServerCall.SimpleForwardingServerCall<>(call) {
            @Override
            public void close(Status status, Metadata trailers) {
                long duration = System.currentTimeMillis() - startTime;
                log.info("Appel {} -> {} ({} ms)", methodName, status.getCode(), duration);
                super.close(status, trailers);
            }
        };

        return next.startCall(loggingCall, headers);
    }
}
