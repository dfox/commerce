# Commerce Example

An e-commerce application which demonstrates DDD and CQRS concepts.

## Building & Running
To build or run the project, use one of the following tasks:


| Task | Description |
|------|-------------|
| `./gradlew test`    | Run the tests     |
| `./gradlew build`   | Build the project |
| `./gradlew run`     | Run the server    |

If the server starts successfully, you'll see the following output:
```
2024-12-04 14:32:45.584 [main] INFO  Application - Application started in 0.303 seconds.
2024-12-04 14:32:45.682 [main] INFO  Application - Responding at http://0.0.0.0:8080
```

## Frontend
The React app lives in `frontend/`. Gradle downloads Node, builds the app and packages it into the server's resources, so it's served at http://localhost:8080/ with no separate step.

To work on the frontend, run `./gradlew run` in one terminal and `./gradlew -t processResources` in another. Gradle rebuilds the app whenever a frontend file changes, without restarting the server, and you refresh the browser to see the result.
