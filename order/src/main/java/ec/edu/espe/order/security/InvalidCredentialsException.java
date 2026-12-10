package ec.edu.espe.order.security;

public class InvalidCredentialsException extends RuntimeException {

	public InvalidCredentialsException() {
		super("The users service rejected the credentials");
	}

}
