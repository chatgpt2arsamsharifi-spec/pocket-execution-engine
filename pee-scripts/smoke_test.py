from statistics import mean, median

values = [12, 18, 19, 21, 30, 42]
print({"count": len(values), "mean": mean(values), "median": median(values), "range": max(values) - min(values)})
