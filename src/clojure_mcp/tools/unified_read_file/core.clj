(ns clojure-mcp.tools.unified-read-file.core
  "Core implementation for the read-file tool.
   This namespace contains the pure functionality without any MCP-specific code."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure-mcp.utils.file :as file-utils]))

(defn add-line-numbers
  "Prefix each line of content with a cat -n style line number (\"%6d\\t\")
   starting at start-line. If expected-line-count is provided, it disambiguates
   empty files from files containing blank lines."
  ([content start-line]
   (add-line-numbers content start-line nil))
  ([content start-line expected-line-count]
   (let [content (or content "")
         has-expected-count? (some? expected-line-count)
         lines (cond
                 (and has-expected-count? (zero? expected-line-count)) []
                 (empty? content) (if has-expected-count? [""] [])
                 :else (str/split content #"\n" -1))
         lines (if has-expected-count?
                 (take expected-line-count lines)
                 lines)]
     (str/join "\n"
               (map-indexed (fn [i line]
                              (format "%6d\t%s" (+ start-line i) line))
                            lines)))))

(defn find-matching-line-indices
  "Find all line indices that match the given pattern."
  [lines pattern]
  (when pattern
    (keep-indexed
     (fn [idx line]
       (when (re-find pattern line)
         idx))
     lines)))

(defn create-block
  "Create a block around a matching line with context."
  [line-idx total-lines context-before context-after]
  {:start (max 0 (- line-idx context-before))
   :end (min (dec total-lines) (+ line-idx context-after))
   :match-lines [line-idx]})

(defn merge-two-blocks
  "Merge two overlapping blocks into one."
  [block1 block2]
  {:start (:start block1)
   :end (:end block2)
   :match-lines (vec (concat (:match-lines block1) (:match-lines block2)))})

(defn overlapping?
  "Check if two blocks overlap or are within merge-threshold lines of each other."
  [block1 block2 merge-threshold]
  (>= (+ (:end block1) merge-threshold) (:start block2)))

(defn merge-overlapping-blocks
  "Merge blocks that overlap or are within merge-threshold lines of each other."
  [blocks merge-threshold]
  (reduce
   (fn [merged-blocks block]
     (if (empty? merged-blocks)
       [block]
       (let [last-block (last merged-blocks)]
         (if (overlapping? last-block block merge-threshold)
           (conj (vec (butlast merged-blocks))
                 (merge-two-blocks last-block block))
           (conj merged-blocks block)))))
   []
   (sort-by :start blocks)))

(defn format-block
  "Format a single block with line numbers and match indicators."
  [lines block]
  (let [block-lines (subvec (vec lines) (:start block) (inc (:end block)))
        match-set (set (:match-lines block))]
    (map-indexed
     (fn [idx line]
       (let [line-num (+ (:start block) idx)]
         {:line-num line-num
          :content line
          :is-match (contains? match-set line-num)}))
     block-lines)))

(defn generate-text-collapsed-view
  "Generate a collapsed view of a text file based on pattern matches."
  [content pattern-str context-before context-after]
  (if (str/blank? pattern-str)
    {:error true
     :message "Pattern is required for collapsed view of non-Clojure files"}
    (try
      (let [pattern (re-pattern pattern-str)
            lines (str/split-lines content)
            matching-indices (find-matching-line-indices lines pattern)]
        (if (empty? matching-indices)
          {:view (str "No matches found for pattern: " pattern-str)
           :pattern-info {:pattern pattern-str
                          :match-count 0
                          :total-lines (count lines)}}
          (let [blocks (map #(create-block % (count lines) context-before context-after)
                            matching-indices)
                merged-blocks (merge-overlapping-blocks blocks 20)
                formatted-blocks (map #(format-block lines %) merged-blocks)]
            {:view (str/join
                    "\n...\n"
                    (map (fn [block]
                           (str/join "\n"
                                     (map (fn [{:keys [line-num content is-match]}]
                                            (format "%4d%s %s"
                                                    (inc line-num)
                                                    (if is-match " >" "  ")
                                                    content))
                                          block)))
                         formatted-blocks))
             :pattern-info {:pattern pattern-str
                            :match-count (count matching-indices)
                            :total-lines (count lines)
                            :blocks-count (count merged-blocks)}})))
      (catch Exception e
        {:error true
         :message (str "Error processing pattern: " (.getMessage e))}))))

(def short-file-max-line-length
  "Per-line limit for a file with only one or two lines (minified JS, one-line
   EDN or JSON). The regular limit would hide almost all of such a file."
  20000)

(defn read-file
  "Reads a file from the filesystem, with optional line offset and limit.
   
   Parameters:
   - path: The validated and normalized path to the file
   - offset: Line number to start reading from (0-indexed, default 0)
   - limit: Maximum number of lines to read (default 2000)
   - max-line-length: Maximum length per line before truncation (default 1000).
     Raised to short-file-max-line-length when the whole file is one or two lines.
   
   Returns a map with:
   - :content - The file contents as a string
   - :path - The absolute path to the file
   - :truncated? - Whether the file was truncated due to line limit
   - :truncated-by - The reason for truncation (e.g., 'max-lines')
   - :size - The file size in bytes
   - :line-count - The number of lines returned
   - :total-line-count - The total number of lines in the file (only present when truncated)
   - :offset - The line offset used
   - :max-line-length - The max line length used
   - :line-lengths-truncated? - Whether any lines were truncated in length
   
   If the file doesn't exist or cannot be read, returns a map with :error key"
  [path offset limit & {:keys [max-line-length] :or {max-line-length 1000}}]
  (let [file (io/file path)]
    (if (.exists file)
      (if (.isFile file)
        (try
          (if (and (nil? limit) (zero? offset) (nil? max-line-length))
            ;; Simple case - just read the whole file
            {:content (file-utils/slurp-utf8 file)
             :path (.getAbsolutePath file)
             :truncated? false}
            ;; Complex case with limits
            (let [size (.length file)
                  raw-lines (with-open [rdr (io/reader file)]
                              (doall
                               (cond->> (drop offset (line-seq rdr))
                                 limit (take (inc limit)))))
                  ;; the whole file is one or two lines
                  short-file? (and (zero? offset)
                                   (<= (count raw-lines) 2)
                                   (or (nil? limit) (<= (count raw-lines) limit)))
                  line-limit (when max-line-length
                               (if short-file?
                                 (max max-line-length short-file-max-line-length)
                                 max-line-length))
                  too-long? #(and line-limit (> (count %) line-limit))
                  lines (map #(if (too-long? %) (str (subs % 0 line-limit) "...") %)
                             raw-lines)
                  truncated-by-lines? (and limit (> (count lines) limit))
                  ;; If truncated, count total lines in file for accurate message
                  total-line-count (when truncated-by-lines?
                                     (with-open [rdr (io/reader file)]
                                       (count (line-seq rdr))))
                  content-lines (if truncated-by-lines? (take limit lines) lines)
                  content (str/join "\n" content-lines)]
              {:content content
               :path (.getAbsolutePath file)
               :truncated? truncated-by-lines?
               :truncated-by (when truncated-by-lines? "max-lines")
               :size size
               :line-count (count content-lines)
               :total-line-count total-line-count
               :offset offset
               :max-line-length line-limit
               :line-lengths-truncated? (boolean (some too-long? raw-lines))}))
          (catch Exception e
            {:error (str "Error reading file: " (.getMessage e))}))
        {:error (str path " is not a file")})
      {:error (str path " does not exist")})))