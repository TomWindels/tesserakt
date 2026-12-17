# SPARQL
## Installation
* Gradle (Android, Java, Kotlin Multiplatform): this module's artifact ID is `tesserakt-sparql`.
* NPM (Node.js): Coming soon.
## Description
An incremental SPARQL engine, supporting query evaluation on a changing data store. For regular querying, an iterable source of `Quad`s suffices. The engine evaluates every quad exactly once, incrementally updating the output. If the underlying set of data is expected to change over time, an ongoing query evaluation object can be used instead, supporting additions and removals of `Quad`s at any point in time, updating the results accordingly.
## Getting started
### Regular query execution
For regular data stores, executing SPARQL queries is straightforward.
```kt
// generating data
// ... or any other `Iterable<Quad>` source
val store = buildStore {
    /* See rdf-dsl for more information */
    val ex = prefix("ex", "http://example.org/")
    (ex / "tesserakt") (ex / "feature") (ex / "SparqlEngine")
}

// creating the query object
val query = Query.Select("SELECT ?s { ?s ?p ?o }")

// executing the query, getting its results
val bindings = store.query(query) // bindings = [{s = <http://example.org/tesserakt>}]
```
### Ongoing query execution
The incremental evaluation supports mutating the data whilst maintaining up-to-date query results. The most straightforward way of achieving this is by using an `ObservableStore` instance.
```kt
// generating data
val quad = Quad(
    Quad.NamedTerm("tesserakt"),
    // ...,
    // ...
)
val store = ObservableStore()
store.add(quad)

// creating the query object
val query = Query.Select("SELECT ?s { ?s ?p ?o }")

// executing the query, getting its results
// we also could have used `store.queryDeffered(query)`, deferring evaluation until the first request for `results`
// this has the added benefit that the query planner can use the most updated data
//  characteristics (those at the time of querying instead of those at the time of creating the evaluation object)
val evaluation = store.query(query)

// we get its first results
// if this evaluation was created using `queryDeferred()`, it would use the data characteristics
//  of its associated store at this point in time instead
var bindings = evaluation.results // bindings = [{s = <tesserakt>}]

// removing the data - `evaluation.results` will yield different solutions
store.remove(quad)

// we obtain the updated solutions
bindings = evaluation.results // bindings = []

// we no longer care for its results, so we close the observer
// failing to do so would result in both a memory leak and superfluous computations
evaluation.close()

// the ongoing evaluation objects implement the `AutoClosable` interface, meaning that the Kotlin `AutoClosable.use {}`
//  method is available here too:
// `store.query(query).use { evaluation -> ... }`
```
## Module overview
Most projects using the SPARQL engine only have to depend on the main `tesserakt-sparql` module. If you do need access to (some of) the internals, this overview describing the responsibilities of the various internal modules can come in handy.

### The `common` module
Defines external data structures, such as the basic set of SPARQL (output) types (e.g. query bindings).

### The `core` module
Defines internal data structures, such as the SPARQL query AST.

### The `compiler` module
Houses the compiler logic. The compiler is responsible for converting raw query strings into the query AST.

### The `runtime` module
Houses the incremental query evaluation logic. The incremental evaluation calculates the impact of an incoming data change (insertion or deletion), propagates these changes to the entire query state, and updates the results.

### The `endpoint` modules
Houses several submodules to interact and create SPARQL endpoints. See the individual endpoint modules for more information.
