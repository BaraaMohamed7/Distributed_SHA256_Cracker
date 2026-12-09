
package worker.registration;

import java.util.Objects;

public class WorkerRegistration {

    private final RegistrationGateway gateway;

    private boolean registered = false;

    public WorkerRegistration(RegistrationGateway gateway) {
        this.gateway = Objects.requireNonNull(
                gateway,
                "Registration gateway cannot be null"
        );
    }

    public synchronized void register() {

        if (registered) {
            return;
        }

        try {

            boolean acknowledged = gateway.register();

            if (!acknowledged) {
                throw new WorkerRegistrationException(
                        "Coordinator rejected worker registration"
                );
            }

            registered = true;

        } catch (WorkerRegistrationException exception) {

            throw exception;

        } catch (Exception exception) {

            throw new WorkerRegistrationException(
                    "Worker registration failed",
                    exception
            );
        }
    }

    public synchronized boolean isRegistered() {
        return registered;
    }
}
