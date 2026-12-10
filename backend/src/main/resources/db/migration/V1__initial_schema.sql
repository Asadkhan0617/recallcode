CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE users (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  email varchar(254) NOT NULL,
  password_hash varchar(100) NOT NULL,
  name varchar(80) NOT NULL,
  role varchar(10) NOT NULL DEFAULT 'USER' CHECK (role IN ('USER','ADMIN')),
  email_verified_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX users_email_lower_uq ON users (lower(email));

CREATE TABLE user_preferences (
  user_id uuid PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  timezone varchar(60) NOT NULL DEFAULT 'Asia/Kolkata',
  daily_limit int NOT NULL DEFAULT 3 CHECK (daily_limit BETWEEN 1 AND 10),
  target_retention numeric(3,2) NOT NULL DEFAULT 0.90 CHECK (target_retention BETWEEN 0.80 AND 0.95),
  ai_consent_at timestamptz,
  updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE refresh_tokens (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  token_hash char(64) NOT NULL UNIQUE, family_id uuid NOT NULL, expires_at timestamptz NOT NULL,
  revoked_at timestamptz, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX refresh_tokens_family_idx ON refresh_tokens(family_id);
CREATE TABLE email_tokens (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  token_hash char(64) NOT NULL UNIQUE, purpose varchar(10) NOT NULL CHECK (purpose IN ('VERIFY','RESET')),
  expires_at timestamptz NOT NULL, used_at timestamptz, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE auth_attempts (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), ip_hash char(64) NOT NULL, identity_hash char(64) NOT NULL,
  action varchar(20) NOT NULL, succeeded boolean NOT NULL DEFAULT false, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX auth_attempts_window_idx ON auth_attempts(action,ip_hash,identity_hash,created_at DESC);

CREATE TABLE topics (code varchar(40) PRIMARY KEY, name varchar(60) NOT NULL UNIQUE);
CREATE TABLE problems (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), owner_id uuid REFERENCES users(id) ON DELETE CASCADE,
  title varchar(200) NOT NULL, url text, slug varchar(200) NOT NULL, platform varchar(30) NOT NULL DEFAULT 'CUSTOM',
  difficulty varchar(8) NOT NULL CHECK (difficulty IN ('EASY','MEDIUM','HARD')),
  summary varchar(500), created_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX problem_catalog_slug_uq ON problems(platform,slug) WHERE owner_id IS NULL;
CREATE UNIQUE INDEX problem_private_slug_uq ON problems(owner_id,platform,slug) WHERE owner_id IS NOT NULL;
CREATE TABLE problem_topics (
  problem_id uuid NOT NULL REFERENCES problems(id) ON DELETE CASCADE,
  topic_code varchar(40) NOT NULL REFERENCES topics(code) ON DELETE RESTRICT,
  PRIMARY KEY(problem_id,topic_code)
);
CREATE TABLE user_problems (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  problem_id uuid NOT NULL REFERENCES problems(id) ON DELETE CASCADE,
  status varchar(10) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','ARCHIVED')),
  notes text, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(user_id,problem_id), UNIQUE(id,user_id)
);
CREATE TABLE attempts (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), user_id uuid NOT NULL,
  user_problem_id uuid NOT NULL, attempted_at timestamptz NOT NULL,
  outcome varchar(20) NOT NULL CHECK (outcome IN ('SOLVED','SOLVED_WITH_HELP','FAILED')),
  minutes int CHECK (minutes BETWEEN 0 AND 600), hints_used boolean NOT NULL DEFAULT false,
  confidence int CHECK (confidence BETWEEN 1 AND 5), language varchar(20) NOT NULL DEFAULT 'JAVA',
  code text CHECK (length(code) <= 20000), approach text, stuck_note text,
  idempotency_key uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY(user_problem_id,user_id) REFERENCES user_problems(id,user_id) ON DELETE CASCADE,
  UNIQUE(user_id,idempotency_key)
);
CREATE INDEX attempts_problem_date_idx ON attempts(user_problem_id,attempted_at DESC);
CREATE TABLE revision_cards (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), user_id uuid NOT NULL, user_problem_id uuid NOT NULL,
  fsrs_card jsonb NOT NULL, due_at timestamptz NOT NULL, last_reviewed_at timestamptz,
  suspended boolean NOT NULL DEFAULT false, version bigint NOT NULL DEFAULT 0,
  FOREIGN KEY(user_problem_id,user_id) REFERENCES user_problems(id,user_id) ON DELETE CASCADE,
  UNIQUE(user_problem_id), UNIQUE(id,user_id)
);
CREATE INDEX revision_cards_due_idx ON revision_cards(user_id,due_at) WHERE NOT suspended;
CREATE TABLE revision_logs (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), user_id uuid NOT NULL, card_id uuid NOT NULL,
  client_review_id uuid NOT NULL, rating varchar(8) NOT NULL CHECK (rating IN ('AGAIN','HARD','GOOD','EASY')),
  reviewed_at timestamptz NOT NULL, minutes int CHECK(minutes BETWEEN 0 AND 600), elapsed_days double precision NOT NULL,
  scheduled_days double precision NOT NULL, was_due boolean NOT NULL, next_review_at timestamptz NOT NULL, result jsonb NOT NULL,
  scheduler_version varchar(30) NOT NULL DEFAULT 'fsrs-java-1.0.0',
  FOREIGN KEY(card_id,user_id) REFERENCES revision_cards(id,user_id) ON DELETE CASCADE,
  UNIQUE(user_id,client_review_id)
);
CREATE INDEX revision_logs_user_date_idx ON revision_logs(user_id,reviewed_at);
CREATE TABLE mistake_categories (code varchar(30) PRIMARY KEY, name varchar(60) NOT NULL, description text NOT NULL);
INSERT INTO mistake_categories(code,name,description) VALUES
 ('PATTERN_RECOGNITION','Pattern recognition','The approach misses the applicable pattern.'),
 ('LOGICAL_ERROR','Logical error','A concrete input produces a wrong result.'),
 ('EDGE_CASE','Edge case','A boundary input is not handled.'),
 ('DATA_STRUCTURE','Data structure','The selected structure causes wrong results or avoidable cost.'),
 ('TIME_COMPLEXITY','Time complexity','Runtime exceeds what the known constraints allow.'),
 ('SPACE_COMPLEXITY','Space complexity','Memory use exceeds limits or is materially avoidable.'),
 ('IMPLEMENTATION','Implementation','The idea is right but syntax, indexing, overflow, or API use is wrong.'),
 ('CONCEPTUAL','Conceptual','The notes or code show a false underlying belief.'),
 ('INEFFICIENT','Inefficient','A materially better approach exists beyond micro-optimization.');
CREATE TABLE ai_analyses (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  attempt_id uuid NOT NULL REFERENCES attempts(id) ON DELETE CASCADE,
  status varchar(12) NOT NULL CHECK(status IN ('PENDING','RUNNING','SUCCEEDED','FAILED')),
  input_hash char(64) NOT NULL, usage_date date NOT NULL, global_usage_date date NOT NULL, provider varchar(30), model varchar(60), prompt_version varchar(20),
  verdict varchar(24), result jsonb, error_code varchar(40), retries int NOT NULL DEFAULT 0,
  input_tokens int, output_tokens int, latency_ms int, started_at timestamptz, completed_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE ai_daily_usage (
  user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE, usage_date date NOT NULL,
  reserved_count int NOT NULL DEFAULT 0 CHECK(reserved_count>=0), PRIMARY KEY(user_id,usage_date)
);
CREATE TABLE ai_global_daily_usage (
  usage_date date PRIMARY KEY, reserved_count int NOT NULL DEFAULT 0 CHECK(reserved_count>=0)
);
CREATE INDEX ai_analyses_status_created_idx ON ai_analyses(status,created_at);
CREATE UNIQUE INDEX ai_analysis_running_attempt_uq ON ai_analyses(attempt_id) WHERE status IN ('PENDING','RUNNING');
CREATE TABLE analysis_mistakes (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), analysis_id uuid NOT NULL REFERENCES ai_analyses(id) ON DELETE CASCADE,
  category_code varchar(30) NOT NULL REFERENCES mistake_categories(code), source varchar(8) NOT NULL DEFAULT 'AI' CHECK(source IN ('AI','USER')),
  severity varchar(6), line_start int, line_end int, explanation varchar(500) NOT NULL, counterexample jsonb, hint text,
  confidence numeric(3,2), feedback varchar(8) CHECK(feedback IN ('AGREE','DISAGREE'))
);

CREATE TABLE notification_preferences (
  user_id uuid PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE, email_enabled boolean NOT NULL DEFAULT false,
  send_hour int NOT NULL DEFAULT 19 CHECK(send_hour BETWEEN 0 AND 23), unsubscribe_token_hash char(64) UNIQUE
);
CREATE TABLE notifications (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  type varchar(30) NOT NULL, channel varchar(10) NOT NULL CHECK(channel IN ('EMAIL')),
  local_date date NOT NULL, dedupe_key varchar(120) NOT NULL UNIQUE,
  status varchar(10) NOT NULL CHECK(status IN ('PENDING','SENT','FAILED','SKIPPED')),
  payload jsonb NOT NULL, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE notification_delivery_logs (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), notification_id uuid NOT NULL REFERENCES notifications(id) ON DELETE CASCADE,
  attempt_no int NOT NULL, succeeded boolean NOT NULL, provider_message_id text, error text,
  UNIQUE(notification_id,attempt_no)
);
CREATE TABLE notification_unsubscribe_tokens (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  token_hash char(64) NOT NULL UNIQUE, expires_at timestamptz NOT NULL, used_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO topics(code,name) VALUES
 ('ARRAYS','Arrays'),('HASHING','Hashing'),('TWO_POINTERS','Two Pointers'),('SLIDING_WINDOW','Sliding Window'),
 ('STACK','Stack'),('BINARY_SEARCH','Binary Search'),('LINKED_LIST','Linked List'),('TREES','Trees'),('GRAPHS','Graphs'),
 ('DYNAMIC_PROGRAMMING','Dynamic Programming'),('HEAP','Heap'),('BACKTRACKING','Backtracking'),('INTERVALS','Intervals'),('GREEDY','Greedy');

-- Titles, difficulty and topic labels only; no third-party problem statements are copied.
INSERT INTO problems(owner_id,title,slug,platform,difficulty,summary) VALUES
 (NULL,'Two Sum','two-sum','LEETCODE','EASY',NULL),
 (NULL,'Valid Parentheses','valid-parentheses','LEETCODE','EASY',NULL),
 (NULL,'Merge Two Sorted Lists','merge-two-sorted-lists','LEETCODE','EASY',NULL),
 (NULL,'Best Time to Buy and Sell Stock','best-time-to-buy-and-sell-stock','LEETCODE','EASY',NULL),
 (NULL,'Valid Palindrome','valid-palindrome','LEETCODE','EASY',NULL),
 (NULL,'Invert Binary Tree','invert-binary-tree','LEETCODE','EASY',NULL),
 (NULL,'Maximum Depth of Binary Tree','maximum-depth-of-binary-tree','LEETCODE','EASY',NULL),
 (NULL,'Contains Duplicate','contains-duplicate','LEETCODE','EASY',NULL),
 (NULL,'Binary Search','binary-search','LEETCODE','EASY',NULL),
 (NULL,'Flood Fill','flood-fill','LEETCODE','EASY',NULL),
 (NULL,'Climbing Stairs','climbing-stairs','LEETCODE','EASY',NULL),
 (NULL,'Reverse Linked List','reverse-linked-list','LEETCODE','EASY',NULL),
 (NULL,'Longest Substring Without Repeating Characters','longest-substring-without-repeating-characters','LEETCODE','MEDIUM',NULL),
 (NULL,'Longest Repeating Character Replacement','longest-repeating-character-replacement','LEETCODE','MEDIUM',NULL),
 (NULL,'Minimum Window Substring','minimum-window-substring','LEETCODE','HARD',NULL),
 (NULL,'3Sum','3sum','LEETCODE','MEDIUM',NULL),
 (NULL,'Container With Most Water','container-with-most-water','LEETCODE','MEDIUM',NULL),
 (NULL,'Longest Palindromic Substring','longest-palindromic-substring','LEETCODE','MEDIUM',NULL),
 (NULL,'Product of Array Except Self','product-of-array-except-self','LEETCODE','MEDIUM',NULL),
 (NULL,'Maximum Subarray','maximum-subarray','LEETCODE','MEDIUM',NULL),
 (NULL,'Search in Rotated Sorted Array','search-in-rotated-sorted-array','LEETCODE','MEDIUM',NULL),
 (NULL,'Find Minimum in Rotated Sorted Array','find-minimum-in-rotated-sorted-array','LEETCODE','MEDIUM',NULL),
 (NULL,'Koko Eating Bananas','koko-eating-bananas','LEETCODE','MEDIUM',NULL),
 (NULL,'Merge Intervals','merge-intervals','LEETCODE','MEDIUM',NULL),
 (NULL,'Insert Interval','insert-interval','LEETCODE','MEDIUM',NULL),
 (NULL,'Non-overlapping Intervals','non-overlapping-intervals','LEETCODE','MEDIUM',NULL),
 (NULL,'Reverse Nodes in K-Group','reverse-nodes-in-k-group','LEETCODE','HARD',NULL),
 (NULL,'Reorder List','reorder-list','LEETCODE','MEDIUM',NULL),
 (NULL,'Remove Nth Node From End of List','remove-nth-node-from-end-of-list','LEETCODE','MEDIUM',NULL),
 (NULL,'Copy List with Random Pointer','copy-list-with-random-pointer','LEETCODE','MEDIUM',NULL),
 (NULL,'Binary Tree Level Order Traversal','binary-tree-level-order-traversal','LEETCODE','MEDIUM',NULL),
 (NULL,'Validate Binary Search Tree','validate-binary-search-tree','LEETCODE','MEDIUM',NULL),
 (NULL,'Lowest Common Ancestor of a BST','lowest-common-ancestor-of-a-binary-search-tree','LEETCODE','MEDIUM',NULL),
 (NULL,'Kth Smallest Element in a BST','kth-smallest-element-in-a-bst','LEETCODE','MEDIUM',NULL),
 (NULL,'Construct Binary Tree from Preorder and Inorder Traversal','construct-binary-tree-from-preorder-and-inorder-traversal','LEETCODE','MEDIUM',NULL),
 (NULL,'Number of Islands','number-of-islands','LEETCODE','MEDIUM',NULL),
 (NULL,'Clone Graph','clone-graph','LEETCODE','MEDIUM',NULL),
 (NULL,'Course Schedule','course-schedule','LEETCODE','MEDIUM',NULL),
 (NULL,'Pacific Atlantic Water Flow','pacific-atlantic-water-flow','LEETCODE','MEDIUM',NULL),
 (NULL,'Graph Valid Tree','graph-valid-tree','LEETCODE','MEDIUM',NULL),
 (NULL,'Rotting Oranges','rotting-oranges','LEETCODE','MEDIUM',NULL),
 (NULL,'Combination Sum','combination-sum','LEETCODE','MEDIUM',NULL),
 (NULL,'Word Search','word-search','LEETCODE','MEDIUM',NULL),
 (NULL,'Subsets','subsets','LEETCODE','MEDIUM',NULL),
 (NULL,'Permutations','permutations','LEETCODE','MEDIUM',NULL),
 (NULL,'House Robber','house-robber','LEETCODE','MEDIUM',NULL),
 (NULL,'Coin Change','coin-change','LEETCODE','MEDIUM',NULL),
 (NULL,'Longest Increasing Subsequence','longest-increasing-subsequence','LEETCODE','MEDIUM',NULL),
 (NULL,'Unique Paths','unique-paths','LEETCODE','MEDIUM',NULL),
 (NULL,'Edit Distance','edit-distance','LEETCODE','MEDIUM',NULL),
 (NULL,'Decode Ways','decode-ways','LEETCODE','MEDIUM',NULL),
 (NULL,'Word Break','word-break','LEETCODE','MEDIUM',NULL),
 (NULL,'Trapping Rain Water','trapping-rain-water','LEETCODE','HARD',NULL),
 (NULL,'Largest Rectangle in Histogram','largest-rectangle-in-histogram','LEETCODE','HARD',NULL),
 (NULL,'Daily Temperatures','daily-temperatures','LEETCODE','MEDIUM',NULL),
 (NULL,'Top K Frequent Elements','top-k-frequent-elements','LEETCODE','MEDIUM',NULL),
 (NULL,'Find Median from Data Stream','find-median-from-data-stream','LEETCODE','HARD',NULL),
 (NULL,'Sliding Window Maximum','sliding-window-maximum','LEETCODE','HARD',NULL),
 (NULL,'Median of Two Sorted Arrays','median-of-two-sorted-arrays','LEETCODE','HARD',NULL),
 (NULL,'LRU Cache','lru-cache','LEETCODE','MEDIUM',NULL),
 (NULL,'Time Based Key-Value Store','time-based-key-value-store','LEETCODE','MEDIUM',NULL),
 (NULL,'Word Ladder','word-ladder','LEETCODE','HARD',NULL),
 (NULL,'Serialize and Deserialize Binary Tree','serialize-and-deserialize-binary-tree','LEETCODE','HARD',NULL),
 (NULL,'Regular Expression Matching','regular-expression-matching','LEETCODE','HARD',NULL),
 (NULL,'N-Queens','n-queens','LEETCODE','HARD',NULL),
 (NULL,'Jump Game','jump-game','LEETCODE','MEDIUM',NULL),
 (NULL,'Gas Station','gas-station','LEETCODE','MEDIUM',NULL),
 (NULL,'Meeting Rooms II','meeting-rooms-ii','LEETCODE','MEDIUM',NULL),
 (NULL,'Kth Largest Element in an Array','kth-largest-element-in-an-array','LEETCODE','MEDIUM',NULL),
 (NULL,'Search a 2D Matrix','search-a-2d-matrix','LEETCODE','MEDIUM',NULL),
 (NULL,'Spiral Matrix','spiral-matrix','LEETCODE','MEDIUM',NULL),
 (NULL,'Set Matrix Zeroes','set-matrix-zeroes','LEETCODE','MEDIUM',NULL),
 (NULL,'Rotate Image','rotate-image','LEETCODE','MEDIUM',NULL),
 (NULL,'Add Two Numbers','add-two-numbers','LEETCODE','MEDIUM',NULL),
 (NULL,'Merge k Sorted Lists','merge-k-sorted-lists','LEETCODE','HARD',NULL),
 (NULL,'Word Search II','word-search-ii','LEETCODE','HARD',NULL),
 (NULL,'Task Scheduler','task-scheduler','LEETCODE','MEDIUM',NULL),
 (NULL,'Minimum Cost to Connect Sticks','minimum-cost-to-connect-sticks','LEETCODE','MEDIUM',NULL),
 (NULL,'Redundant Connection','redundant-connection','LEETCODE','MEDIUM',NULL),
 (NULL,'Accounts Merge','accounts-merge','LEETCODE','MEDIUM',NULL),
 (NULL,'Find the Duplicate Number','find-the-duplicate-number','LEETCODE','MEDIUM',NULL),
 (NULL,'Longest Consecutive Sequence','longest-consecutive-sequence','LEETCODE','MEDIUM',NULL),
 (NULL,'Subarray Sum Equals K','subarray-sum-equals-k','LEETCODE','MEDIUM',NULL),
 (NULL,'Min Cost Climbing Stairs','min-cost-climbing-stairs','LEETCODE','EASY',NULL),
 (NULL,'Partition Equal Subset Sum','partition-equal-subset-sum','LEETCODE','MEDIUM',NULL),
 (NULL,'Burst Balloons','burst-balloons','LEETCODE','HARD',NULL),
 (NULL,'Palindrome Partitioning','palindrome-partitioning','LEETCODE','MEDIUM',NULL),
 (NULL,'Implement Trie','implement-trie-prefix-tree','LEETCODE','MEDIUM',NULL),
 (NULL,'Design Add and Search Words Data Structure','design-add-and-search-words-data-structure','LEETCODE','MEDIUM',NULL),
 (NULL,'Find K Closest Elements','find-k-closest-elements','LEETCODE','MEDIUM',NULL),
 (NULL,'Minimum Number of Arrows to Burst Balloons','minimum-number-of-arrows-to-burst-balloons','LEETCODE','MEDIUM',NULL),
 (NULL,'Candy','candy','LEETCODE','HARD',NULL),
 (NULL,'Valid Sudoku','valid-sudoku','LEETCODE','MEDIUM',NULL),
 (NULL,'Text Justification','text-justification','LEETCODE','HARD',NULL),
 (NULL,'Surrounded Regions','surrounded-regions','LEETCODE','MEDIUM',NULL),
 (NULL,'All Nodes Distance K in Binary Tree','all-nodes-distance-k-in-binary-tree','LEETCODE','MEDIUM',NULL),
 (NULL,'Path Sum III','path-sum-iii','LEETCODE','MEDIUM',NULL),
 (NULL,'Maximum Product Subarray','maximum-product-subarray','LEETCODE','MEDIUM',NULL),
 (NULL,'Interleaving String','interleaving-string','LEETCODE','MEDIUM',NULL),
 (NULL,'Best Time to Buy and Sell Stock with Cooldown','best-time-to-buy-and-sell-stock-with-cooldown','LEETCODE','MEDIUM',NULL),
 (NULL,'Find All Anagrams in a String','find-all-anagrams-in-a-string','LEETCODE','MEDIUM',NULL),
 (NULL,'Minimum Path Sum','minimum-path-sum','LEETCODE','MEDIUM',NULL),
 (NULL,'Reverse Integer','reverse-integer','LEETCODE','MEDIUM',NULL),
 (NULL,'String to Integer (atoi)','string-to-integer-atoi','LEETCODE','MEDIUM',NULL),
 (NULL,'First Missing Positive','first-missing-positive','LEETCODE','HARD',NULL),
 (NULL,'Find Peak Element','find-peak-element','LEETCODE','MEDIUM',NULL),
 (NULL,'Remove Duplicates from Sorted Array','remove-duplicates-from-sorted-array','LEETCODE','EASY',NULL),
 (NULL,'Move Zeroes','move-zeroes','LEETCODE','EASY',NULL),
 (NULL,'Reverse String','reverse-string','LEETCODE','EASY',NULL),
 (NULL,'Majority Element','majority-element','LEETCODE','EASY',NULL),
 (NULL,'Power of Two','power-of-two','LEETCODE','EASY',NULL),
 (NULL,'Number of 1 Bits','number-of-1-bits','LEETCODE','EASY',NULL),
 (NULL,'Missing Number','missing-number','LEETCODE','EASY',NULL),
 (NULL,'Single Number','single-number','LEETCODE','EASY',NULL),
 (NULL,'Same Tree','same-tree','LEETCODE','EASY',NULL),
 (NULL,'Symmetric Tree','symmetric-tree','LEETCODE','EASY',NULL),
 (NULL,'Path Sum','path-sum','LEETCODE','EASY',NULL),
 (NULL,'Diameter of Binary Tree','diameter-of-binary-tree','LEETCODE','EASY',NULL),
 (NULL,'Balanced Binary Tree','balanced-binary-tree','LEETCODE','EASY',NULL),
 (NULL,'Subtree of Another Tree','subtree-of-another-tree','LEETCODE','EASY',NULL),
 (NULL,'Implement Queue using Stacks','implement-queue-using-stacks','LEETCODE','EASY',NULL),
 (NULL,'Min Stack','min-stack','LEETCODE','MEDIUM',NULL),
 (NULL,'Evaluate Reverse Polish Notation','evaluate-reverse-polish-notation','LEETCODE','MEDIUM',NULL),
 (NULL,'Car Fleet','car-fleet','LEETCODE','MEDIUM',NULL),
 (NULL,'Generate Parentheses','generate-parentheses','LEETCODE','MEDIUM',NULL),
 (NULL,'Letter Combinations of a Phone Number','letter-combinations-of-a-phone-number','LEETCODE','MEDIUM',NULL),
 (NULL,'Word Pattern','word-pattern','LEETCODE','EASY',NULL),
 (NULL,'Group Anagrams','group-anagrams','LEETCODE','MEDIUM',NULL),
 (NULL,'Encode and Decode Strings','encode-and-decode-strings','LEETCODE','MEDIUM',NULL),
 (NULL,'Find Minimum in Rotated Array with Duplicates','find-minimum-in-rotated-array-with-duplicates','LEETCODE','HARD',NULL),
 (NULL,'Longest Common Subsequence','longest-common-subsequence','LEETCODE','MEDIUM',NULL),
 (NULL,'Distinct Subsequences','distinct-subsequences','LEETCODE','HARD',NULL),
 (NULL,'Shortest Path in Binary Matrix','shortest-path-in-binary-matrix','LEETCODE','MEDIUM',NULL),
 (NULL,'Min Cost to Connect All Points','min-cost-to-connect-all-points','LEETCODE','MEDIUM',NULL),
 (NULL,'Network Delay Time','network-delay-time','LEETCODE','MEDIUM',NULL),
 (NULL,'Reconstruct Itinerary','reconstruct-itinerary','LEETCODE','HARD',NULL),
 (NULL,'Longest Increasing Path in a Matrix','longest-increasing-path-in-a-matrix','LEETCODE','HARD',NULL),
 (NULL,'Maximum Profit in Job Scheduling','maximum-profit-in-job-scheduling','LEETCODE','HARD',NULL),
 (NULL,'Russian Doll Envelopes','russian-doll-envelopes','LEETCODE','HARD',NULL),
 (NULL,'Minimum Interval to Include Each Query','minimum-interval-to-include-each-query','LEETCODE','HARD',NULL),
 (NULL,'Design Twitter','design-twitter','LEETCODE','MEDIUM',NULL),
 (NULL,'Design In-Memory File System','design-in-memory-file-system','LEETCODE','HARD',NULL),
 (NULL,'Basic Calculator','basic-calculator','LEETCODE','HARD',NULL),
 (NULL,'Maximum XOR of Two Numbers in an Array','maximum-xor-of-two-numbers-in-an-array','LEETCODE','MEDIUM',NULL),
 (NULL,'Sort Colors','sort-colors','LEETCODE','MEDIUM',NULL),
 (NULL,'Next Permutation','next-permutation','LEETCODE','MEDIUM',NULL),
 (NULL,'Find First and Last Position of Element','find-first-and-last-position-of-element','LEETCODE','MEDIUM',NULL),
 (NULL,'Combination Sum II','combination-sum-ii','LEETCODE','MEDIUM',NULL),
 (NULL,'Unique Paths II','unique-paths-ii','LEETCODE','MEDIUM',NULL),
 (NULL,'Triangle','triangle','LEETCODE','MEDIUM',NULL),
 (NULL,'Word Break II','word-break-ii','LEETCODE','HARD',NULL),
 (NULL,'Minimum Deletions to Make Character Frequencies Unique','minimum-deletions-to-make-character-frequencies-unique','LEETCODE','MEDIUM',NULL),
 (NULL,'Task Scheduler II','task-scheduler-ii','LEETCODE','MEDIUM',NULL),
 (NULL,'Find Eventual Safe States','find-eventual-safe-states','LEETCODE','MEDIUM',NULL),
 (NULL,'Maximum Performance of a Team','maximum-performance-of-a-team','LEETCODE','HARD',NULL),
 (NULL,'My Calendar I','my-calendar-i','LEETCODE','MEDIUM',NULL),
 (NULL,'Range Sum Query - Immutable','range-sum-query-immutable','LEETCODE','EASY',NULL),
 (NULL,'Range Sum Query 2D - Immutable','range-sum-query-2d-immutable','LEETCODE','MEDIUM',NULL),
 (NULL,'Maximal Square','maximal-square','LEETCODE','MEDIUM',NULL),
 (NULL,'Maximal Rectangle','maximal-rectangle','LEETCODE','HARD',NULL),
 (NULL,'Minimum Remove to Make Valid Parentheses','minimum-remove-to-make-valid-parentheses','LEETCODE','MEDIUM',NULL),
 (NULL,'Simplify Path','simplify-path','LEETCODE','MEDIUM',NULL),
 (NULL,'Asteroid Collision','asteroid-collision','LEETCODE','MEDIUM',NULL),
 (NULL,'Remove K Digits','remove-k-digits','LEETCODE','MEDIUM',NULL),
 (NULL,'Find the Town Judge','find-the-town-judge','LEETCODE','EASY',NULL),
 (NULL,'Minimum Genetic Mutation','minimum-genetic-mutation','LEETCODE','MEDIUM',NULL),
 (NULL,'Open the Lock','open-the-lock','LEETCODE','MEDIUM',NULL),
 (NULL,'Is Graph Bipartite?','is-graph-bipartite','LEETCODE','MEDIUM',NULL),
 (NULL,'Accounts Merge II','accounts-merge-ii','LEETCODE','MEDIUM',NULL),
 (NULL,'Best Time to Buy and Sell Stock IV','best-time-to-buy-and-sell-stock-iv','LEETCODE','HARD',NULL),
 (NULL,'Partition Labels','partition-labels','LEETCODE','MEDIUM',NULL),
 (NULL,'Hand of Straights','hand-of-straights','LEETCODE','MEDIUM',NULL),
 (NULL,'Reorganize String','reorganize-string','LEETCODE','MEDIUM',NULL),
 (NULL,'Find K Pairs with Smallest Sums','find-k-pairs-with-smallest-sums','LEETCODE','MEDIUM',NULL),
 (NULL,'Sliding Puzzle','sliding-puzzle','LEETCODE','HARD',NULL),
 (NULL,'Maximum Sum Circular Subarray','maximum-sum-circular-subarray','LEETCODE','MEDIUM',NULL),
 (NULL,'Shortest Common Supersequence','shortest-common-supersequence','LEETCODE','HARD',NULL);

INSERT INTO problem_topics(problem_id,topic_code)
SELECT p.id, mapping.code FROM problems p JOIN (VALUES
 ('two-sum','HASHING'),('valid-parentheses','STACK'),('merge-two-sorted-lists','LINKED_LIST'),
 ('best-time-to-buy-and-sell-stock','ARRAYS'),('valid-palindrome','TWO_POINTERS'),('invert-binary-tree','TREES'),
 ('maximum-depth-of-binary-tree','TREES'),('contains-duplicate','HASHING'),('binary-search','BINARY_SEARCH'),
 ('flood-fill','GRAPHS'),('climbing-stairs','DYNAMIC_PROGRAMMING'),('reverse-linked-list','LINKED_LIST'),
 ('longest-substring-without-repeating-characters','SLIDING_WINDOW'),('longest-repeating-character-replacement','SLIDING_WINDOW'),
 ('minimum-window-substring','SLIDING_WINDOW'),('3sum','TWO_POINTERS'),('container-with-most-water','TWO_POINTERS'),
 ('longest-palindromic-substring','DYNAMIC_PROGRAMMING'),('product-of-array-except-self','ARRAYS'),('maximum-subarray','DYNAMIC_PROGRAMMING'),
 ('search-in-rotated-sorted-array','BINARY_SEARCH'),('find-minimum-in-rotated-sorted-array','BINARY_SEARCH'),('koko-eating-bananas','BINARY_SEARCH'),
 ('merge-intervals','INTERVALS'),('insert-interval','INTERVALS'),('non-overlapping-intervals','GREEDY'),
 ('reverse-nodes-in-k-group','LINKED_LIST'),('reorder-list','LINKED_LIST'),('remove-nth-node-from-end-of-list','TWO_POINTERS'),('copy-list-with-random-pointer','HASHING'),
 ('binary-tree-level-order-traversal','TREES'),('validate-binary-search-tree','TREES'),('lowest-common-ancestor-of-a-binary-search-tree','TREES'),
 ('kth-smallest-element-in-a-bst','TREES'),('construct-binary-tree-from-preorder-and-inorder-traversal','TREES'),('number-of-islands','GRAPHS'),
 ('clone-graph','GRAPHS'),('course-schedule','GRAPHS'),('pacific-atlantic-water-flow','GRAPHS'),('graph-valid-tree','GRAPHS'),('rotting-oranges','GRAPHS'),
 ('combination-sum','BACKTRACKING'),('word-search','BACKTRACKING'),('subsets','BACKTRACKING'),('permutations','BACKTRACKING'),
 ('house-robber','DYNAMIC_PROGRAMMING'),('coin-change','DYNAMIC_PROGRAMMING'),('longest-increasing-subsequence','DYNAMIC_PROGRAMMING'),
 ('unique-paths','DYNAMIC_PROGRAMMING'),('edit-distance','DYNAMIC_PROGRAMMING'),('decode-ways','DYNAMIC_PROGRAMMING'),('word-break','DYNAMIC_PROGRAMMING'),
 ('trapping-rain-water','TWO_POINTERS'),('largest-rectangle-in-histogram','STACK'),('daily-temperatures','STACK'),
 ('top-k-frequent-elements','HEAP'),('find-median-from-data-stream','HEAP'),('sliding-window-maximum','SLIDING_WINDOW'),('median-of-two-sorted-arrays','BINARY_SEARCH'),
 ('lru-cache','HASHING'),('time-based-key-value-store','BINARY_SEARCH'),('word-ladder','GRAPHS'),('serialize-and-deserialize-binary-tree','TREES'),
 ('regular-expression-matching','DYNAMIC_PROGRAMMING'),('n-queens','BACKTRACKING'),('jump-game','GREEDY'),('gas-station','GREEDY'),
 ('meeting-rooms-ii','INTERVALS'),('kth-largest-element-in-an-array','HEAP'),('search-a-2d-matrix','BINARY_SEARCH'),
 ('spiral-matrix','ARRAYS'),('set-matrix-zeroes','ARRAYS'),('rotate-image','ARRAYS'),('add-two-numbers','LINKED_LIST'),
 ('merge-k-sorted-lists','HEAP'),('word-search-ii','BACKTRACKING'),('task-scheduler','HEAP'),('redundant-connection','GRAPHS'),
 ('accounts-merge','GRAPHS'),('find-the-duplicate-number','TWO_POINTERS'),('longest-consecutive-sequence','HASHING'),('subarray-sum-equals-k','HASHING'),
 ('min-cost-climbing-stairs','DYNAMIC_PROGRAMMING'),('partition-equal-subset-sum','DYNAMIC_PROGRAMMING'),('burst-balloons','DYNAMIC_PROGRAMMING'),
 ('palindrome-partitioning','BACKTRACKING'),('implement-trie-prefix-tree','TREES'),('design-add-and-search-words-data-structure','TREES'),
 ('find-k-closest-elements','BINARY_SEARCH'),('minimum-number-of-arrows-to-burst-balloons','INTERVALS'),('candy','GREEDY'),
 ('valid-sudoku','HASHING'),('text-justification','ARRAYS'),('surrounded-regions','GRAPHS'),('all-nodes-distance-k-in-binary-tree','TREES'),
 ('path-sum-iii','TREES'),('maximum-product-subarray','DYNAMIC_PROGRAMMING'),('interleaving-string','DYNAMIC_PROGRAMMING'),
 ('best-time-to-buy-and-sell-stock-with-cooldown','DYNAMIC_PROGRAMMING'),('find-all-anagrams-in-a-string','SLIDING_WINDOW'),('minimum-path-sum','DYNAMIC_PROGRAMMING'),
 ('first-missing-positive','ARRAYS'),('find-peak-element','BINARY_SEARCH'),('move-zeroes','TWO_POINTERS'),('majority-element','ARRAYS'),
 ('single-number','ARRAYS'),('same-tree','TREES'),('symmetric-tree','TREES'),('diameter-of-binary-tree','TREES'),('balanced-binary-tree','TREES'),
 ('min-stack','STACK'),('evaluate-reverse-polish-notation','STACK'),('car-fleet','STACK'),('generate-parentheses','BACKTRACKING'),
 ('group-anagrams','HASHING'),('network-delay-time','GRAPHS'),('maximum-sum-circular-subarray','DYNAMIC_PROGRAMMING'),('maximal-square','DYNAMIC_PROGRAMMING')
) AS mapping(slug,code) ON p.slug=mapping.slug AND p.owner_id IS NULL JOIN topics t ON t.code=mapping.code
ON CONFLICT DO NOTHING;
