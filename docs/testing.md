# Testing

The testing strategy for this application relies heavily on the layering and encapsulation provided by the ports and adapters architecture. It allows for a very high level of code coverage, while at the same time, reducing the amount of testing code needed and duplicate code.

Achieving a high level of test coverage is often seen as showing diminishing returns. This is often due to testing too many layers at once, resulting in an explosion of cyclomatic complexity.

As calls propagate through each layer, the number of branches possible grows exponentially and require setup and coordination of lots of different systems before the test can even exercise the lower layers. By testing each layer separately, the tests can be simpler and more focused.

## Domain tests

Aggregates, entities, and value objects are immutable classes with pure methods. They can be verified by creating an instance in some state, calling one its methods, and verifying the return value. 

## Service tests

Services rely solely on interfaces to perform side effects, so they can be tested using mocks to stand in for its adapters. This significantly reduces testing time and allows testing of error conditions which are difficult to replicate in live infrastructure.

## Integration tests

These test the ports against their actual implementations. They ensure that the contracts defined in the interfaces perform correctly with each system, using the real infrastructure. 

## Application integration tests

Because each layer is so thoroughly tested, tests which exercise the fully running application, such as via its REST API, need only focus on the "green path", making them simpler and fewer in number. All endpoints are still tested to ensure the application is wired and integrated correctly, but edge cases can be ignored since lower level tests cover them. 
