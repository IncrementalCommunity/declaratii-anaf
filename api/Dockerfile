# Java 25 runtime (Eclipse Temurin)
FROM eclipse-temurin:25-jre

# Set the working directory inside the container
WORKDIR /app

# Copy the output of ./gradlew :api:installDist
COPY build/install/api /app

# Expose the port the app runs on
EXPOSE 5000

# Command to run the application
CMD ["/app/bin/api"]
