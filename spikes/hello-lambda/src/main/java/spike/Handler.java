package spike;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.net.URI;

/** Spike: proves SQS -> container Lambda (Java 25) -> S3 round trip on Floci. */
public class Handler implements RequestHandler<SQSEvent, String> {

    private final S3Client s3 = S3Client.builder()
            .endpointOverride(URI.create(System.getenv().getOrDefault("AWS_ENDPOINT_URL", "http://floci:4566")))
            .forcePathStyle(true)
            .httpClient(software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient.create())
            .build();

    @Override
    public String handleRequest(SQSEvent event, Context ctx) {
        var runtime = "java=" + Runtime.version() + " endpoint=" + System.getenv("AWS_ENDPOINT_URL");
        System.out.println("SPIKE " + runtime + " records=" + event.getRecords().size());
        for (var msg : event.getRecords()) {
            System.out.println("SPIKE body=" + msg.getBody());
            s3.putObject(PutObjectRequest.builder().bucket("spike-out").key("seen-" + msg.getMessageId() + ".txt").build(),
                    RequestBody.fromString(runtime + "\n" + msg.getBody()));
        }
        return "ok";
    }
}
