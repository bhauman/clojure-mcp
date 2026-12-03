(ns clojure-mcp.tools.unified-read-file.core-test
  (:require
   [clojure.test :refer [deftest is testing use-fixtures]]
   [clojure-mcp.tools.unified-read-file.core :as read-file-core]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;; Setup test fixtures
(def ^:dynamic *test-dir* nil)
(def ^:dynamic *test-file* nil)
(def ^:dynamic *large-test-file* nil)

(defn create-test-files-fixture [f]
  (let [test-dir (io/file (System/getProperty "java.io.tmpdir") "clojure-mcp-test")
        test-file (io/file test-dir "test-file.txt")
        large-file (io/file test-dir "large-test-file.txt")]

    ;; Create test directory
    (.mkdirs test-dir)

    ;; Create small test file
    (spit test-file "Line 1\nLine 2\nLine 3\nLine 4\nLine 5")

    ;; Create large test file with 100 lines
    (with-open [w (io/writer large-file)]
      (doseq [i (range 1 101)]
        (.write w (str "This is line " i " of the test file.\n"))))

    ;; Bind dynamic vars for test
    (binding [*test-dir* test-dir
              *test-file* test-file
              *large-test-file* large-file]
      (try
        (f)
        (finally
          ;; Clean up
          (doseq [file [test-file large-file]]
            (when (.exists file)
              (.delete file)))
          (.delete test-dir))))))

(use-fixtures :each create-test-files-fixture)

(deftest read-file-test
  (testing "Reading a small file entirely"
    (let [result (read-file-core/read-file (.getPath *test-file*) 0 1000)]
      (is (map? result))
      (is (contains? result :content))
      (is (not (:truncated? result)))
      (is (= 5 (count (str/split (:content result) #"\n"))))
      (is (= (.getAbsolutePath *test-file*) (:path result)))))

  (testing "Reading with offset"
    (let [result (read-file-core/read-file (.getPath *test-file*) 2 1000)]
      (is (map? result))
      (is (= 3 (count (str/split (:content result) #"\n"))))
      (is (str/starts-with? (:content result) "Line 3"))
      (is (not (:truncated? result)))))

  (testing "Reading with limit"
    (let [result (read-file-core/read-file (.getPath *test-file*) 0 2)]
      (is (map? result))
      (is (= 2 (count (str/split (:content result) #"\n"))))
      (is (str/starts-with? (:content result) "Line 1"))
      (is (:truncated? result))
      (is (= "max-lines" (:truncated-by result)))
      (is (= 2 (:line-count result)))
      (is (= 5 (:total-line-count result)))))

  (testing "Reading with offset and limit"
    (let [result (read-file-core/read-file (.getPath *test-file*) 1 2)]
      (is (map? result))
      (is (= 2 (count (str/split (:content result) #"\n"))))
      (is (str/starts-with? (:content result) "Line 2"))
      (is (:truncated? result))
      ;; total-line-count should be total lines in file, not remaining from offset
      (is (= 5 (:total-line-count result)))))

  (testing "Reading with line length limit"
    (let [result (read-file-core/read-file (.getPath *large-test-file*) 0 5 :max-line-length 10)]
      (is (map? result))
      (is (= 5 (count (str/split (:content result) #"\n"))))
      (is (every? #(str/includes? % "...") (str/split (:content result) #"\n")))
      (is (:line-lengths-truncated? result))
      (is (= 100 (:total-line-count result))))))

(deftest short-file-line-length-test
  (let [long-line (apply str (repeat 5000 "x"))
        write! (fn [name content]
                 (let [f (io/file *test-dir* name)]
                   (spit f content)
                   (.getPath f)))]
    (testing "a one-line file is not cut at the regular line limit"
      (let [result (read-file-core/read-file (write! "one.json" long-line) 0 2000
                                             :max-line-length 1000)]
        (is (= long-line (:content result)))
        (is (false? (:line-lengths-truncated? result)))
        (is (= read-file-core/short-file-max-line-length (:max-line-length result)))))

    (testing "a one-line file past the short-file limit is still truncated"
      (let [huge (apply str (repeat (inc read-file-core/short-file-max-line-length) "y"))
            result (read-file-core/read-file (write! "huge.json" huge) 0 2000
                                             :max-line-length 1000)]
        (is (:line-lengths-truncated? result))
        (is (str/ends-with? (:content result) "..."))))

    (testing "files with more lines keep the regular limit"
      (let [result (read-file-core/read-file (write! "three.txt" (str long-line "\na\nb")) 0 2000
                                             :max-line-length 1000)]
        (is (:line-lengths-truncated? result))
        (is (= 1000 (:max-line-length result)))))

    (testing "a limit or offset into a longer file keeps the regular limit"
      (let [path (write! "many.txt" (str long-line "\n" long-line "\na\nb"))]
        (is (= 1000 (:max-line-length (read-file-core/read-file path 0 1 :max-line-length 1000))))
        (is (= 1000 (:max-line-length (read-file-core/read-file path 2 2000 :max-line-length 1000))))))

    (testing "a literal ... in content is not reported as truncation"
      (let [result (read-file-core/read-file (write! "dots.txt" "a...\nb\nc") 0 2000
                                             :max-line-length 1000)]
        (is (false? (:line-lengths-truncated? result)))))))

(deftest read-file-error-test
  (testing "Reading non-existent file"
    (let [result (read-file-core/read-file (.getPath (io/file *test-dir* "nonexistent.txt")) 0 1000)]
      (is (map? result))
      (is (contains? result :error))
      (is (str/includes? (:error result) "does not exist"))))

  (testing "Reading a directory instead of a file"
    (let [result (read-file-core/read-file (.getPath *test-dir*) 0 1000)]
      (is (map? result))
      (is (contains? result :error))
      (is (str/includes? (:error result) "is not a file")))))

(deftest add-line-numbers-test
  (testing "numbers each line starting at one"
    (is (= "     1\talpha\n     2\tbeta"
           (read-file-core/add-line-numbers "alpha\nbeta" 1))))

  (testing "honors non-zero starting lines"
    (is (= "    10\talpha\n    11\tbeta"
           (read-file-core/add-line-numbers "alpha\nbeta" 10))))

  (testing "preserves trailing blank lines"
    (is (= "     1\talpha\n     2\t"
           (read-file-core/add-line-numbers "alpha\n" 1))))

  (testing "empty content without expected line count produces no numbered line"
    (is (= "" (read-file-core/add-line-numbers "" 1))))

  (testing "expected line count distinguishes empty files from blank lines"
    (is (= "" (read-file-core/add-line-numbers "" 1 0)))
    (is (= "     1\t" (read-file-core/add-line-numbers "" 1 1)))))