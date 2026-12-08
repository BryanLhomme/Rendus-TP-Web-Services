package fr.ynov.shop.order;

import fr.ynov.shop.order.v1.CreateOrderRequest;
import fr.ynov.shop.order.v1.CreateOrderResult;
import fr.ynov.shop.order.v1.GetOrderRequest;
import fr.ynov.shop.order.v1.Order;
import fr.ynov.shop.order.v1.OrderError;
import fr.ynov.shop.order.v1.OrderServiceGrpc;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.springframework.grpc.server.service.GrpcService;

@GrpcService
public class OrderGrpcService extends OrderServiceGrpc.OrderServiceImplBase {

    private OrderProcessor processor;

    public OrderGrpcService(OrderProcessor processor) {
        this.processor = processor;
    }

    // Unary : on cree une commande
    @Override
    public void createOrder(CreateOrderRequest request, StreamObserver<Order> responseObserver) {
        try {
            Order order = processor.createOrder(request);
            responseObserver.onNext(order);
            responseObserver.onCompleted();
        } catch (StatusRuntimeException e) {
            responseObserver.onError(e);
        }
    }

    // Unary : on relit une commande
    @Override
    public void getOrder(GetOrderRequest request, StreamObserver<Order> responseObserver) {
        Order order = processor.findOrder(request.getId());
        if (order == null) {
            responseObserver.onError(
                    OrderProcessor.error(Status.NOT_FOUND, "order-service", "Commande inconnue : " + request.getId()));
            return;
        }
        responseObserver.onNext(order);
        responseObserver.onCompleted();
    }

    // Bidirectionnel : des qu'une commande arrive, on renvoie direct le resultat.
    // Si une commande plante, on renvoie l'erreur et on continue.
    @Override
    public StreamObserver<CreateOrderRequest> createOrders(StreamObserver<CreateOrderResult> responseObserver) {
        return new StreamObserver<CreateOrderRequest>() {

            int index = 0;

            @Override
            public void onNext(CreateOrderRequest request) {
                CreateOrderResult.Builder result = CreateOrderResult.newBuilder().setIndex(index);
                index++;

                try {
                    result.setOrder(processor.createOrder(request));
                } catch (StatusRuntimeException e) {
                    String message = e.getStatus().getDescription();
                    result.setError(OrderError.newBuilder()
                            .setCode(e.getStatus().getCode().name())
                            .setMessage(message)
                            .setSource(serviceName(message)));
                }

                responseObserver.onNext(result.build());
            }

            @Override
            public void onError(Throwable t) {
                System.out.println("Le client a interrompu le lot : " + t.getMessage());
            }

            @Override
            public void onCompleted() {
                responseObserver.onCompleted();
            }
        };
    }

    // On choppe le nom du service entre crochets, genre "[catalog-service] ..."
    private String serviceName(String message) {
        if (message != null && message.startsWith("[") && message.contains("]")) {
            return message.substring(1, message.indexOf("]"));
        }
        return "order-service";
    }
}
