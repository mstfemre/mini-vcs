# Mini VCS

A small version control system written in plain Java for a Data Structures and Algorithms course. It records versions of text files, supports branches and three-way merges, and can undo and redo its own operations.

Nothing from `java.util` is used: the hash map, heap, stack, dynamic array, merge sort and SHA-256 are implemented in this repository.

## Features

- `add`, `unstage`, `commit`, `status`, `log`, `checkout`, `branch`, `merge`, `diff`
- `undo` / `redo` for the last 100 operations
- Minimal line diffs (Myers) and interactive conflict resolution
- Nested directories, `blame`, and history filters by author, date and file
- ASCII history graph
- `verify` detects any altered object
- `save` / `load` the whole repository as one text file

## Build and run

Java 17 or newer is required.

```sh
javac -d out src/*.java
./mvcs help          # Linux, macOS
mvcs.bat help        # Windows
```

The program works on the current directory, so call it by its full path from another folder:

```sh
mkdir /tmp/demo && cd /tmp/demo
/path/to/mini-vcs/mvcs run /path/to/mini-vcs/testdata/conflict.txt
```

## Example

```
$ mvcs log --graph --oneline
* 119cf006 (main) Merge side
|\
| * d84b25d2 (side) Edit the ending
* | 944bd01d Edit the opening
|/
* d525004e Initial draft
```

## How it works

| Part | Approach |
|---|---|
| Storage | Content-addressed blobs, trees and commits; unchanged files and directories are shared between versions |
| Ancestor queries | Generation numbers and skew-binary jump pointers: O(log V) on linear history |
| Common ancestor | Jump pointers on linear history, generation-ordered heap when there are merges |
| Diff | Linear-space Myers algorithm after removing lines that cannot match |
| Merge | Three-way merge against the closest common ancestor; nothing is written until every conflict is resolved |
| Undo / redo | Two stacks of deltas |

Some measurements (Intel Core i7-13650HX, OpenJDK 27):

- An ancestor query on 100,000 versions visits 30 of them; following parents one by one visits 33,335.
- 100 versions of 1,000 files, with one file changed per version, take 1.9 MB instead of 104.9 MB as full copies.

The full analysis is in the [design report](docs/Design_Report.pdf). All commands are described in the [user manual](docs/User_Manual.pdf).

## Tests

```sh
javac -d out src/*.java test/*.java
for t in TestAlgorithms TestStorage TestRepository TestCli TestArchive; do java -cp out $t; done
java -cp out Bench 1000 10000 100000
```

## Known limits

- The state file is rewritten by every changing command, so `commit` grows with the number of tracked files.
- Changed files are stored in full, without line deltas.
- Only UTF-8 text files are supported, and renames are recorded as a deletion and an addition.
